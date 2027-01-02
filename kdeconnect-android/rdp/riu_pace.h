/*
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

/*
 * Keeps the laptop's picture from falling behind on a slow line.
 *
 * GNOME always sends pictures in full quality, and as many as it likes: on a slow line they queue up for
 * many seconds. Confirming them late does not help, it still sends two or three more a second. But it can
 * be paused, and then it keeps only the newest picture. So on a slow line the phone asks for one picture at
 * a time, and for the next shortly before that one is complete. On a fast line the output stays open.
 *
 * Each picture says when it was made. Two clocks never agree, so the youngest picture of the last minute
 * counts as "no delay", and any other is as old as it is behind that one. Only its first piece counts for
 * that, or on a slow line the time that a picture takes to come in would look normal after a while.
 *
 * Only arithmetic, no clock and no thread of its own: pace_test.c runs it against a made-up laptop and line.
 */
#pragma once

#include <stdbool.h>
#include <stdint.h>

enum
{
	PACE_LATE_MS = 400,     /* a picture this much behind means that the line is full */
	PACE_GOOD_MS = 150,     /* below this there is room */
	PACE_QUEUE_MS = 100,    /* a picture this much later than its size explains had to wait for others */
	PACE_LONG_MS = 500,     /* so long for one picture is too long to have two on the way */
	PACE_AGAIN_MS = 300,    /* nothing came: nothing had changed, or GNOME missed the question */
	PACE_AGAIN_MOST = 900,  /* on a line so slow that even the pieces of a picture come far apart */
	PACE_BUSY = 1500,       /* bytes in PACE_AGAIN_MS that are more than GNOME's own measuring */
	PACE_PATIENCE_MS = 5000, /* ask again after this in any case, or four times this while bytes come */
	PACE_MEMORY_MS = 30000, /* the youngest picture is remembered for one to two of these */
	PACE_TRIAL_MS = 4000,   /* before the next try without pauses, doubled after each that fails */
	PACE_TRIAL_MOST = 64000,
	PACE_SAVING = 50 * 1024, /* bytes a second, at most */
	PACE_DAY_MS = 86400000
};

typedef enum
{
	PACE_NOTHING,
	PACE_PAUSE,
	PACE_ASK, /* for one picture. The output is paused before and after */
	PACE_OPEN
} PaceOrder;

typedef struct
{
	bool paused, saving, slow;
	int age; /* of the newest picture, in ms */
	bool known;
	int64_t base, baseNext, baseSince; /* how far the clocks are apart, at the least */
	int late, good;                    /* in a row */
	int64_t asked;
	bool answered;
	bool ahead; /* asked while another picture was still coming in */
	uint64_t heard; /* bytes, at [heardAt] */
	int64_t heardAt;
	bool whole;       /* a picture has just been completed */
	uint64_t before;  /* bytes up to then, or a moment ago */
	int64_t beforeAt;
	int took;         /* how long the last picture was coming in */
	int turn;         /* from a question to the first piece of its answer, on an empty line */
	int64_t partial;  /* since when the next one has been coming in, 0 if it is not */
	int64_t freeSince;
	int64_t trial, patience; /* not free again before this, and how long that is next time */
	int64_t due;             /* saving data: no question before this */
} Pace;

/** The output is open at the start. */
static inline void paceStart(Pace* p)
{
	*p = (Pace){ .patience = PACE_TRIAL_MS };
}

/** [MS-RDPEGFX] 2.2.2.11: hours, minutes, seconds and milliseconds in one number */
static inline int64_t paceStamp(uint32_t t)
{
	return (((t >> 22) * 60 + ((t >> 16) & 63)) * 60 + ((t >> 10) & 63)) * (int64_t)1000 + (t & 1023);
}

/** The shorter way around midnight */
static inline int64_t paceAround(int64_t ms)
{
	ms %= PACE_DAY_MS;
	if (ms >= PACE_DAY_MS / 2)
		ms -= PACE_DAY_MS;
	else if (ms < -PACE_DAY_MS / 2)
		ms += PACE_DAY_MS;
	return ms;
}

static inline int paceAge(Pace* p, int64_t whole, int64_t apart, int64_t now)
{
	if (!p->known)
	{
		p->known = true;
		p->base = p->baseNext = apart;
		p->baseSince = now;
	}
	else if (now - p->baseSince >= PACE_MEMORY_MS)
	{
		p->base = p->baseNext;
		p->baseNext = apart;
		p->baseSince = now;
	}
	if (paceAround(apart - p->base) < 0)
		p->base = apart;
	if (paceAround(apart - p->baseNext) < 0)
		p->baseNext = apart;
	return (int)paceAround(whole - p->base);
}

/** A picture is complete. [stamp] is when the laptop made it, [now] any clock of the phone in ms. */
static inline void paceArrived(Pace* p, uint32_t stamp, int bytes, int64_t now)
{
	const int64_t first = p->partial ? p->partial : now;
	p->age = paceAge(p, paceAround(now - paceStamp(stamp)), paceAround(first - paceStamp(stamp)), now);
	p->whole = true;
	p->ahead = false;
	p->late = p->age > PACE_LATE_MS ? p->late + 1 : 0;
	p->good = p->age < PACE_GOOD_MS ? p->good + 1 : 0;
	p->took = (int)(now - first);
	if (!p->answered && now - p->age >= p->asked)
	{
		p->answered = true;
		p->turn = (int)(now - p->age - p->asked);
	}
	if (p->late >= 2)
		p->slow = true;
	if (p->saving)
		p->due = (p->due > now ? p->due : now) + (int64_t)bytes * 1000 / PACE_SAVING;
}

static inline int paceAgain(const Pace* p)
{
	return p->age < PACE_AGAIN_MS ? PACE_AGAIN_MS : p->age > PACE_AGAIN_MOST ? PACE_AGAIN_MOST : p->age;
}

/**
 * What to do now. Call it again until there is nothing. [wait] is the time
 * until the next call in ms, or -1. [received] counts all bytes of the connection. Call it after each of them
 * too: a picture that takes long to come in is the first sign of a slow line.
 */
static inline PaceOrder paceStep(Pace* p, uint64_t received, int64_t now, int* wait)
{
	*wait = -1;
	if (p->whole)
	{
		p->before = received;
		p->beforeAt = now;
		p->whole = false;
		p->partial = 0;
	}
	else
	{
		const bool busy = received - p->before >= PACE_BUSY;
		if (busy && !p->partial)
			p->partial = now;
		if (now - p->beforeAt >= PACE_AGAIN_MS)
		{
			/* GNOME's own measuring never stops, and must not add up to a picture */
			if (!busy)
				p->partial = 0;
			p->before = received;
			p->beforeAt = now;
		}
	}
	if (!p->paused)
	{
		const bool slow = p->late >= 2 || (p->partial && now - p->partial > PACE_LATE_MS);
		if (!p->saving && !slow)
			return PACE_NOTHING;
		if (!p->saving)
		{
			p->slow = true;
			if (now - p->freeSince > PACE_TRIAL_MOST)
				p->patience = PACE_TRIAL_MS;
			p->trial = now + p->patience;
			p->patience = p->patience * 2 < PACE_TRIAL_MOST ? p->patience * 2 : PACE_TRIAL_MOST;
		}
		/* What is under way has to get through first */
		p->paused = true;
		p->asked = now;
		p->answered = false;
		p->good = 0;
		p->heard = received;
		p->heardAt = now;
		*wait = paceAgain(p);
		return PACE_PAUSE;
	}
	bool quiet = false;
	if (now - p->heardAt >= paceAgain(p))
	{
		quiet = (int64_t)(received - p->heard) * PACE_AGAIN_MS < PACE_BUSY * (now - p->heardAt);
		/* Whatever else keeps the line busy, the picture must never stand still for good */
		quiet |= now - p->asked >= PACE_PATIENCE_MS && !p->partial;
		quiet |= now - p->asked >= 4 * PACE_PATIENCE_MS;
		p->heard = received;
		p->heardAt = now;
	}
	if (!p->saving && p->good >= 10 && now >= p->trial)
	{
		p->paused = false;
		p->freeSince = now;
		p->whole = true;
		p->slow = false;
		p->late = 0;
		return PACE_OPEN;
	}
	/* The answer is coming in: the next one can set out so that it gets here right behind it. Not while older
	 * ones wait on the line, which shows in the last one: it was later than its own size explains. And not
	 * when one takes so long that the gap between two hardly matters, but a second one in the queue does. */
	const bool empty = p->age < p->took + PACE_QUEUE_MS && p->took < PACE_LONG_MS;
	const int64_t early = empty && p->partial && !p->answered && p->partial > p->asked ? p->partial + (p->took > p->turn ? p->took - p->turn : 0) : 0;
	const bool soon = early && now >= early && !p->saving && !p->ahead;
	if ((p->answered || quiet || soon) && now >= p->due)
	{
		p->asked = p->heardAt = now;
		p->heard = received;
		p->answered = false;
		p->ahead = soon;
		*wait = paceAgain(p);
		return PACE_ASK;
	}
	const int64_t next = p->heardAt + paceAgain(p);
	*wait = (int)((p->answered && p->due > now ? p->due : early > now && early < next ? early : next) - now);
	if (*wait < 1)
		*wait = 1;
	return PACE_NOTHING;
}

static inline void paceSave(Pace* p, bool on)
{
	p->saving = on;
	p->due = 0;
	if (on)
		p->slow = false;
}
