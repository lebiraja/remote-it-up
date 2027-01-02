/*
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

/* cc -Wall -Wextra -Werror -o /tmp/pace_test pace_test.c && /tmp/pace_test
 *
 * The laptop here follows gnome-remote-desktop 51.1: grd-rdp-gfx-frame-controller.c decides how many
 * pictures it sends, grd-rdp-network-autodetection.c how long the way is. Its delay counts what waits on the
 * line, so a full line makes it send more. */
#include "riu_pace.h"

#include <stdio.h>

enum { MAX = 20000, FREE = 1 << 30, STEP = 1, ENCODE = 45 };

typedef struct
{
	int kbit, way;  /* ms in one direction */
	int bytes;      /* of each picture */
	int every;      /* ms between two changes on the screen, 0 for none */
	bool save, pace;
	int other;      /* bytes of something else every 70 ms, such as sound */
	int64_t clock;  /* how far the laptop's is ahead */
} Line;
typedef struct
{
	int pictures, age, worst, kbyte; /* of the second half */
	bool slow;
} Result;

static uint32_t stampOf(int64_t ms)
{
	ms = (ms % PACE_DAY_MS + PACE_DAY_MS) % PACE_DAY_MS;
	return (uint32_t)((ms / 3600000) << 22 | (ms / 60000 % 60) << 16 | (ms / 1000 % 60) << 10 | ms % 1000);
}

static int64_t made[MAX], arrives[MAX], confirmed[MAX];

static int lastSecond(const int64_t* times, int count, int64_t now)
{
	int n = 0;
	while (n < count && times[count - 1 - n] > now - 1000)
		n++;
	return n;
}

static Result run(Line l, int seconds)
{
	Pace p;
	paceStart(&p);
	paceSave(&p, l.save);
	const int64_t end = seconds * 1000;
	int sent = 0, got = 0, acked = 0, slots = FREE, limit = 2, count = 0;
	enum { INACTIVE, ACTIVE, LOWERING } throttle = INACTIVE;
	bool pending = true, open = true, asked = false;
	int64_t encoding = -1, lineFree = 0, sum = 0, worst = 0, bytes = 0, next = 0;
	uint64_t received = 0;
	struct { int64_t at; PaceOrder what; } orders[64];
	int orderFirst = 0, orderCount = 0;
	int rtt = 0, rttSum = 0, pings = 0, pongs = 0, old = 0;
	static int64_t pongAt[MAX], pingAt[MAX];

	for (int64_t now = 1; now < end && sent < MAX; now += STEP)
	{
		if (l.every && now % l.every == 0)
			pending = true;
		for (; orderCount && orders[orderFirst].at <= now; orderFirst = (orderFirst + 1) % 64, orderCount--)
		{
			open = orders[orderFirst].what == PACE_OPEN;
			asked = orders[orderFirst].what == PACE_ASK;
		}
		if (now % 70 == 0)
		{
			pingAt[pings] = now;
			pongAt[pings++] = (lineFree > now ? lineFree : now) + 2 * l.way;
		}
		bool measured = false;
		for (; pongs < pings && pongAt[pongs] <= now; pongs++, measured = true)
			rttSum += (int)(pongAt[pongs] - pingAt[pongs]);
		for (; measured && pongAt[old] <= now - 500; old++)
			rttSum -= (int)(pongAt[old] - pingAt[old]);
		if (measured)
			rtt = rttSum / (pongs - old);
		const int now_limit = rtt * 60 / 1000 + 2 < 60 ? rtt * 60 / 1000 + 2 : 60;
		for (; acked < got && confirmed[acked] <= now; )
		{
			acked++;
			const int open_frames = sent - acked, enc = lastSecond(made, sent, now), ack = lastSecond(confirmed, acked, now);
			const int more = enc > ack ? 0 : ack + 1 - enc;
			if (throttle == ACTIVE)
			{
				if (open_frames <= 1)
					throttle = INACTIVE, slots = FREE;
				else if (now_limit < limit)
					throttle = LOWERING, slots = 0;
				else
					limit = now_limit, slots = more;
			}
			else if (throttle == LOWERING)
			{
				if (open_frames < now_limit)
					throttle = INACTIVE, slots = FREE;
				else if (open_frames == now_limit)
					throttle = ACTIVE, slots = more;
			}
		}
		if (encoding >= 0 && now >= encoding)
		{
			encoding = -1;
			made[sent] = now;
			lineFree = (lineFree > now ? lineFree : now) + (int64_t)l.bytes * 8 / l.kbit;
			arrives[sent++] = lineFree + l.way;
			const int enc = lastSecond(made, sent, now), ack = lastSecond(confirmed, acked, now);
			if (throttle == INACTIVE)
			{
				limit = now_limit;
				if (sent - acked >= limit)
					throttle = ACTIVE, slots = 0;
			}
			else if (throttle == ACTIVE)
			{
				if (now_limit < limit)
					throttle = LOWERING, slots = 0;
				else
					limit = now_limit, slots = enc > ack + 1 ? 0 : ack + 2 - enc;
			}
		}
		if (pending && (open || asked) && encoding < 0 && slots > 0)
		{
			pending = false;
			encoding = now + ENCODE;
		}
		asked = false;
		for (; got < sent && arrives[got] <= now; got++)
		{
			const int64_t age = now - made[got] - l.way;
			confirmed[got] = now + l.way;
			paceArrived(&p, stampOf(made[got] + l.clock), l.bytes, now);
			next = now;
			if (now > end / 2)
			{
				sum += age, count++, bytes += l.bytes;
				worst = age > worst ? age : worst;
			}
		}
		/* A picture comes bit by bit */
		const int64_t rest = sent && arrives[sent - 1] > now ? (arrives[sent - 1] - now) * l.kbit / 8 : 0;
		const int64_t here = (int64_t)sent * l.bytes - rest + (int64_t)pongs * (150 + l.other);
		if (here >= (int64_t)received + 1600 || (measured && here > (int64_t)received))
		{
			received = (uint64_t)here;
			next = now;
		}
		if (l.pace && next >= 0 && now >= next)
		{
			int wait;
			for (PaceOrder what; (what = paceStep(&p, received, now, &wait)) != PACE_NOTHING;)
				orders[(orderFirst + orderCount++) % 64] = (__typeof__(orders[0])){ now + l.way, what };
			next = wait < 0 ? -1 : now + wait;
		}
	}
	const int half = seconds / 2;
	return (Result){ count / half, count ? (int)(sum / count) : -1, (int)worst, (int)(bytes / half / 1000), p.slow };
}

static bool equal(Result a, Result b)
{
	return a.pictures == b.pictures && a.age == b.age && a.worst == b.worst && a.kbyte == b.kbyte && a.slow == b.slow;
}

static int failed;
static void check(const char* name, bool ok, Result r)
{
	printf("%s %s: %d pictures/s, %d ms behind, at most %d, %d kB/s%s\n", ok ? "PASS" : "FAIL", name, r.pictures, r.age, r.worst,
	       r.kbyte, r.slow ? ", slow" : "");
	failed += !ok;
}

int main(void)
{
	Result r = run((Line){ 100000, 5, 115000, 33, false, true, 0, 0 }, 60);
	check("a fast line stays free", r.pictures >= 20 && r.age < 30 && !r.slow, r);
	r = run((Line){ 100000, 100, 30000, 33, false, true, 0, 0 }, 60);
	check("a fast line to far away stays free", r.pictures >= 20 && !r.slow, r);

	const int speeds[] = { 8000, 4000, 2000, 1000, 500 };
	for (int i = 0; i < 5; i++)
	{
		char name[80];
		const int one = 115000 * 8 / speeds[i]; /* ms on the line */
		snprintf(name, sizeof(name), "(%d kbit/s, scrolling, without this)", speeds[i]);
		r = run((Line){ speeds[i], 30, 115000, 33, false, false, 0, 0 }, 120);
		check(name, r.age > 1000, r);
		snprintf(name, sizeof(name), "%d kbit/s, scrolling", speeds[i]);
		r = run((Line){ speeds[i], 30, 115000, 33, false, true, 0, 0 }, 120);
		check(name, r.age < 2 * one + 50 && r.kbyte > speeds[i] / 8 * 4 / 10 && r.slow, r);
	}
	r = run((Line){ 1000, 50, 3000, 120, false, true, 0, 0 }, 60);
	check("1000 kbit/s, typing", r.pictures >= 6 && r.age < 100, r);
	r = run((Line){ 2000, 30, 115000, 33, false, true, 1200, 0 }, 120);
	check("2000 kbit/s, something else on the line too", r.pictures >= 1 && r.age < 1000, r);
	r = run((Line){ 20000, 30, 3000, 5000, false, true, 0, 0 }, 60);
	check("a still screen is not a slow line", !r.slow && r.age < 50, r);
	r = run((Line){ 20000, 30, 115000, 33, false, true, 0, 0 }, 60);
	check("20000 kbit/s, scrolling", r.pictures >= 12 && r.age < 400, r);
	r = run((Line){ 20000, 30, 115000, 33, true, true, 0, 0 }, 120);
	check("saving data, scrolling", r.kbyte <= 60 && r.kbyte >= 25 && !r.slow, r);
	r = run((Line){ 20000, 30, 3000, 120, true, true, 0, 0 }, 120);
	check("saving data, typing", r.pictures >= 3 && r.kbyte <= 60, r);

	const Line slow = { 2000, 60, 60000, 33, false, true, 0, 0 };
	Line other = slow;
	const Result same = run(slow, 60);
	other.clock = 7 * 3600000 + 1234;
	r = run(other, 60);
	check("another clock changes nothing", equal(same, r), r);
	other.clock = PACE_DAY_MS - 30000;
	r = run(other, 60);
	check("midnight changes nothing", equal(same, r), r);
	return failed != 0;
}
