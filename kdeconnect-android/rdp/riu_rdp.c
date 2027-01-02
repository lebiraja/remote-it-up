/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-3.0-only
 */

/*
 * The part of FreeRDP that Remote It Up needs, behind the few functions of Rdp.kt: the picture goes
 * straight to an Android surface, touches, mouse and keys go to the laptop.
 *
 * It only ever connects to a unix socket inside the app and only accepts the one certificate it was
 * told about. FreeRDP links OpenSSL (Apache-2.0), which is why this file is GPL version 3.
 */
#include <jni.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdbool.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>

#include <android/log.h>
#include <android/native_window_jni.h>

#include <openssl/evp.h>
#include <openssl/pem.h>

#include <freerdp/client.h>
#include <freerdp/client/channels.h>
#include <freerdp/client/rdpei.h>
#include <freerdp/freerdp.h>
#include <freerdp/gdi/gdi.h>
#include <winpr/synch.h>
#include <winpr/sysinfo.h>

#include "riu_pace.h"

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "KDE/Rdp", __VA_ARGS__)

/* Keep in sync with Rdp.kt */
enum
{
	END_LOST = 0,
	END_CERTIFICATE = 1,
	END_LOGIN = 2,
	END_CLOSED = 3
};
enum
{
	KIND_TOUCH,
	KIND_MOUSE,
	KIND_KEY,
	KIND_UNICODE,
	KIND_WATCH, /* a: whether somebody is looking, so whether the laptop should send anything */
	KIND_REPAINT,
	KIND_SAVE /* a: whether to use less data */
};

typedef struct
{
	int kind, a, b, x, y;
} Event;

typedef struct Session
{
	pthread_t thread;
	pthread_mutex_t lock; /* window, events */
	ANativeWindow* window;
	Event* events;
	size_t count, room;
	HANDLE wake;
	atomic_bool closing, wrongCertificate, pictureSeen;
	char fingerprint[65]; /* SHA-256, lower case hex */
	rdpContext* context;
	jobject listener;

	pcRdpgfxStartFrame startFrame;
	pcRdpgfxSurfaceCommand surfaceCommand;
	pcRdpgfxEndFrame endFrame;
	UINT32 stamp;
	int frameBytes;
	bool hidden; /* nobody is looking. Only for the connection's own thread */

	pthread_mutex_t paceLock; /* all below */
	bool pictures; /* whether they can come now */
	Pace pace;
	int newBytes, newFrames; /* since the last report */
	UINT64 reported;
} Session;

typedef struct
{
	rdpClientContext common;
	Session* session;
} Context;

enum
{
	ASK_TIMES = 8
};

static JavaVM* gVm;
static jmethodID gOnSize, gOnPicture, gOnEnd, gOnLine;

static Session* sessionOf(rdpContext* context)
{
	return ((Context*)context)->session;
}

static JNIEnv* attached(void)
{
	JNIEnv* env = NULL;
	(*gVm)->AttachCurrentThread(gVm, &env, NULL); /* a no-op for a thread that is attached */
	return env;
}

static void callback(Session* s, jmethodID method, int a, int b)
{
	JNIEnv* env = attached();
	if (!env)
		return;
	(*env)->CallVoidMethod(env, s->listener, method, (jint)a, (jint)b);
	if ((*env)->ExceptionCheck(env))
	{
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}
}

/* Picture */

/** Copies only what changed: the window says which part of its next buffer is out of date. */
static void paint(Session* s, rdpGdi* gdi, ARect part)
{
	ANativeWindow_Buffer buffer;
	pthread_mutex_lock(&s->lock);
	bool failed = s->window != NULL;
	if (s->window && ANativeWindow_lock(s->window, &buffer, &part) == 0)
	{
		if (part.left < 0)
			part.left = 0;
		if (part.top < 0)
			part.top = 0;
		if (part.right > buffer.width)
			part.right = buffer.width;
		if (part.bottom > buffer.height)
			part.bottom = buffer.height;
		if (part.right > gdi->width)
			part.right = gdi->width;
		if (part.bottom > gdi->height)
			part.bottom = gdi->height;
		if (part.right > part.left)
		{
			const size_t bytes = 4u * (size_t)(part.right - part.left);
			for (int y = part.top; y < part.bottom; y++)
				memcpy((BYTE*)buffer.bits + 4u * ((size_t)y * buffer.stride + part.left),
				       gdi->primary_buffer + (size_t)y * gdi->stride + 4u * part.left, bytes);
		}
		failed = ANativeWindow_unlockAndPost(s->window) != 0;
	}
	pthread_mutex_unlock(&s->lock);
	if (!failed && !atomic_exchange(&s->pictureSeen, true))
		callback(s, gOnPicture, gdi->width, gdi->height);
}

static void fitWindow(Session* s, rdpGdi* gdi)
{
	pthread_mutex_lock(&s->lock);
	if (s->window)
		ANativeWindow_setBuffersGeometry(s->window, gdi->width, gdi->height,
		                                 WINDOW_FORMAT_RGBX_8888);
	pthread_mutex_unlock(&s->lock);
}

static BOOL beginPaint(rdpContext* context)
{
	(void)context;
	return TRUE;
}

static BOOL endPaint(rdpContext* context)
{
	Session* s = sessionOf(context);
	rdpGdi* gdi = context->gdi;
	HGDI_WND window = gdi->primary->hdc->hwnd;
	if (window->ninvalid < 1)
		return TRUE;
	ARect part = { INT32_MAX, INT32_MAX, 0, 0 };
	for (int i = 0; i < window->ninvalid; i++)
	{
		const GDI_RGN* r = &window->cinvalid[i];
		if (r->x < part.left)
			part.left = r->x;
		if (r->y < part.top)
			part.top = r->y;
		if (r->x + r->w > part.right)
			part.right = r->x + r->w;
		if (r->y + r->h > part.bottom)
			part.bottom = r->y + r->h;
	}
	window->invalid->null = TRUE;
	window->ninvalid = 0;
	paint(s, gdi, part);
	return TRUE;
}

static BOOL desktopResize(rdpContext* context)
{
	Session* s = sessionOf(context);
	const UINT32 width = freerdp_settings_get_uint32(context->settings, FreeRDP_DesktopWidth);
	const UINT32 height = freerdp_settings_get_uint32(context->settings, FreeRDP_DesktopHeight);
	if (!gdi_resize(context->gdi, width, height))
		return FALSE;
	fitWindow(s, context->gdi);
	callback(s, gOnSize, (int)width, (int)height);
	return TRUE;
}

/* How many pictures come, see riu_pace.h */

static Session* sessionOfPictures(RdpgfxClientContext* gfx)
{
	return sessionOf(((rdpGdi*)gfx->custom)->context);
}

static UINT pictureStarts(RdpgfxClientContext* gfx, const RDPGFX_START_FRAME_PDU* frame)
{
	Session* s = sessionOfPictures(gfx);
	s->stamp = frame->timestamp;
	s->frameBytes = 0;
	return s->startFrame(gfx, frame);
}

static UINT pictureData(RdpgfxClientContext* gfx, const RDPGFX_SURFACE_COMMAND* command)
{
	Session* s = sessionOfPictures(gfx);
	s->frameBytes += (int)command->length;
	return s->surfaceCommand(gfx, command);
}

static UINT pictureEnds(RdpgfxClientContext* gfx, const RDPGFX_END_FRAME_PDU* frame)
{
	Session* s = sessionOfPictures(gfx);
	const UINT error = s->endFrame(gfx, frame);
	pthread_mutex_lock(&s->paceLock);
	paceArrived(&s->pace, s->stamp, s->frameBytes, (int64_t)GetTickCount64());
	s->newBytes += s->frameBytes;
	s->newFrames++;
	pthread_mutex_unlock(&s->paceLock);
	SetEvent(s->wake); /* for pace() */
	return error;
}

static void picturesCome(Session* s, bool on)
{
	pthread_mutex_lock(&s->paceLock);
	s->pictures = on;
	s->pace.whole = on;
	pthread_mutex_unlock(&s->paceLock);
}

static void channelConnected(void* c, const ChannelConnectedEventArgs* e)
{
	freerdp_client_OnChannelConnectedEventHandler(c, e);
	Session* s = sessionOf(c);
	RdpgfxClientContext* gfx = e->pInterface;
	if (strcmp(e->name, RDPGFX_DVC_CHANNEL_NAME) != 0 || !gfx->custom)
		return;
	s->startFrame = gfx->StartFrame;
	s->surfaceCommand = gfx->SurfaceCommand;
	s->endFrame = gfx->EndFrame;
	gfx->StartFrame = pictureStarts;
	gfx->SurfaceCommand = pictureData;
	gfx->EndFrame = pictureEnds;
	picturesCome(s, true);
}

static void channelDisconnected(void* c, const ChannelDisconnectedEventArgs* e)
{
	if (strcmp(e->name, RDPGFX_DVC_CHANNEL_NAME) == 0)
		picturesCome(sessionOf(c), false);
	freerdp_client_OnChannelDisconnectedEventHandler(c, e);
}

static void allowPictures(rdpContext* context, bool on)
{
	const RECTANGLE_16 all = { 0, 0, (UINT16)context->gdi->width, (UINT16)context->gdi->height };
	context->update->SuppressOutput(context, on ? 1 : 0, &all);
}

/** Opens and pauses the laptop's output as the line allows. Returns how long to wait for the next time. */
static DWORD pace(Session* s)
{
	const UINT64 now = GetTickCount64();
	UINT64 received = 0;
	int wait = -1, bytes = 0;
	bool report = false, slow = false;
	freerdp_get_stats(s->context->rdp, &received, NULL, NULL, NULL);
	pthread_mutex_lock(&s->paceLock);
	for (PaceOrder what; s->pictures && !s->hidden && (what = paceStep(&s->pace, received, (int64_t)now, &wait)) != PACE_NOTHING;)
	{
		/* One "yes" and "no" might be over before GNOME looks. All of them arrive in one piece, so no time
		 * between them can be lost or added on the way, and the last word is "no". */
		for (int i = 0; what == PACE_ASK && i < ASK_TIMES; i++)
		{
			allowPictures(s->context, true);
			allowPictures(s->context, false);
		}
		if (what != PACE_ASK)
			allowPictures(s->context, what == PACE_OPEN);
	}
	if (s->newFrames > 0 && now - s->reported >= 1000)
	{
		report = true;
		bytes = s->newBytes;
		slow = s->pace.slow;
		/* adb shell setprop log.tag.RiuPace VERBOSE */
		if (__android_log_is_loggable(ANDROID_LOG_VERBOSE, "RiuPace", ANDROID_LOG_INFO))
			__android_log_print(ANDROID_LOG_VERBOSE, "RiuPace", "%d pictures, %d kB, %d ms behind, %s", s->newFrames,
			                    bytes / 1024, s->pace.age, s->pace.paused ? "paced" : "free");
		s->newBytes = s->newFrames = 0;
		s->reported = now;
	}
	else if (s->newFrames > 0)
	{
		const int next = (int)(1000 - (now - s->reported));
		if (wait < 0 || next < wait)
			wait = next;
	}
	pthread_mutex_unlock(&s->paceLock);
	if (report)
		callback(s, gOnLine, bytes, slow);
	return wait < 0 ? INFINITE : (DWORD)wait;
}

/* Connection */

static BOOL preConnect(freerdp* instance)
{
	wPubSub* pubSub = instance->context->pubSub;
	return PubSub_SubscribeChannelConnected(pubSub, channelConnected) >= 0 &&
	       PubSub_SubscribeChannelDisconnected(pubSub, channelDisconnected) >= 0;
}

/**
 * FreeRDP loads its channel for shared drives whenever the line's speed is measured, because Windows
 * wants that. GNOME does not, and the channel is not even built in.
 */
static BOOL loadChannels(freerdp* instance)
{
	rdpSettings* settings = instance->context->settings;
	return freerdp_settings_set_bool(settings, FreeRDP_NetworkAutoDetect, FALSE) &&
	       freerdp_client_load_channels(instance) &&
	       freerdp_settings_set_bool(settings, FreeRDP_NetworkAutoDetect, TRUE);
}

static BOOL postConnect(freerdp* instance)
{
	rdpContext* context = instance->context;
	if (!gdi_init(instance, PIXEL_FORMAT_RGBX32))
		return FALSE;
	context->update->BeginPaint = beginPaint;
	context->update->EndPaint = endPaint;
	context->update->DesktopResize = desktopResize;
	fitWindow(sessionOf(context), context->gdi);
	callback(sessionOf(context), gOnSize, context->gdi->width, context->gdi->height);
	return TRUE;
}

static void postDisconnect(freerdp* instance)
{
	gdi_free(instance);
}

/** The one and only check of who answers. There is no list of known hosts and no way to go on. */
static int verifyCertificate(freerdp* instance, const BYTE* pem, size_t length, const char* host, UINT16 port,
                             DWORD flags)
{
	(void)host;
	(void)port;
	(void)flags;
	Session* s = sessionOf(instance->context);
	char hex[65] = "";
	unsigned char hash[EVP_MAX_MD_SIZE];
	unsigned int size = 0;
	BIO* bio = BIO_new_mem_buf(pem, (int)length);
	X509* certificate = bio ? PEM_read_bio_X509(bio, NULL, NULL, NULL) : NULL;
	if (certificate && X509_digest(certificate, EVP_sha256(), hash, &size) && size == 32)
		for (int i = 0; i < 32; i++)
			snprintf(hex + 2 * i, 3, "%02x", hash[i]);
	X509_free(certificate);
	BIO_free(bio);
	if (strlen(s->fingerprint) == 64 && strcmp(hex, s->fingerprint) == 0)
		return 2; /* for this session only */
	atomic_store(&s->wrongCertificate, true);
	return -1;
}

static BOOL clientNew(freerdp* instance, rdpContext* context)
{
	(void)context;
	instance->PreConnect = preConnect;
	instance->LoadChannels = loadChannels;
	instance->PostConnect = postConnect;
	instance->PostDisconnect = postDisconnect;
	instance->VerifyX509Certificate = verifyCertificate;
	return TRUE;
}

/**
 * FreeRDP's own handling of a cancelled touch says "update" where the protocol wants "up". GNOME
 * ignores that, and the finger would stay down on the laptop.
 */
static void touch(rdpContext* context, const Event* e)
{
	RdpeiClientContext* rdpei = ((rdpClientContext*)context)->rdpei;
	INT32 id = 0;
	if (e->a != FREERDP_TOUCH_CANCEL)
		(void)freerdp_client_handle_touch((rdpClientContext*)context, (UINT32)e->a, e->b, 0, e->x, e->y);
	else if (rdpei)
		(void)rdpei->TouchCancel(rdpei, e->b, e->x, e->y, &id);
}

static void handleEvents(Session* s)
{
	rdpContext* context = s->context;
	Event* events;
	size_t count;
	pthread_mutex_lock(&s->lock);
	events = s->events;
	count = s->count;
	s->events = NULL;
	s->count = s->room = 0;
	ResetEvent(s->wake);
	pthread_mutex_unlock(&s->lock);
	for (size_t i = 0; i < count; i++)
	{
		const Event* e = &events[i];
		switch (e->kind)
		{
			case KIND_TOUCH:
				touch(context, e);
				break;
			case KIND_MOUSE:
				freerdp_input_send_mouse_event(context->input, (UINT16)e->a, (UINT16)e->x, (UINT16)e->y);
				break;
			case KIND_KEY:
				freerdp_input_send_keyboard_event_ex(context->input, e->b, FALSE, (UINT32)e->a);
				break;
			case KIND_UNICODE:
				freerdp_input_send_unicode_keyboard_event(context->input, e->b ? 0 : KBD_FLAGS_RELEASE, (UINT16)e->a);
				break;
			case KIND_WATCH:
				s->hidden = !e->a;
				pthread_mutex_lock(&s->paceLock);
				const bool open = e->a && !s->pace.paused;
				pthread_mutex_unlock(&s->paceLock);
				allowPictures(context, open);
				break;
			case KIND_REPAINT:
				if (context->gdi && context->gdi->primary_buffer)
				{
					fitWindow(s, context->gdi);
					paint(s, context->gdi, (ARect){ 0, 0, context->gdi->width, context->gdi->height });
				}
				break;
			case KIND_SAVE:
				pthread_mutex_lock(&s->paceLock);
				paceSave(&s->pace, e->a != 0);
				pthread_mutex_unlock(&s->paceLock);
				break;
			default:
				break;
		}
	}
	free(events);
}

static void* run(void* argument)
{
	Session* s = argument;
	rdpContext* context = s->context;
	freerdp* instance = context->instance;
	int end = END_LOST;

	if (freerdp_client_start(context) == 0 && !atomic_load(&s->closing) && freerdp_connect(instance))
	{
		HANDLE handles[MAXIMUM_WAIT_OBJECTS];
		while (!atomic_load(&s->closing) && !freerdp_shall_disconnect_context(context))
		{
			handles[0] = s->wake;
			const DWORD count = freerdp_get_event_handles(context, &handles[1], MAXIMUM_WAIT_OBJECTS - 1);
			if (count == 0 || WaitForMultipleObjects(count + 1, handles, FALSE, pace(s)) == WAIT_FAILED)
				break;
			handleEvents(s);
			if (!freerdp_check_event_handles(context))
				break;
		}
	}
	const UINT32 error = freerdp_get_last_error(context);
	if (atomic_load(&s->closing))
		end = END_CLOSED;
	else if (atomic_load(&s->wrongCertificate))
		end = END_CERTIFICATE;
	else if (error == FREERDP_ERROR_CONNECT_LOGON_FAILURE || error == FREERDP_ERROR_AUTHENTICATION_FAILED ||
	         error == FREERDP_ERROR_CONNECT_WRONG_PASSWORD)
		end = END_LOGIN;
	LOGI("ended with %d, %s", end, freerdp_get_last_error_name(error));
	freerdp_disconnect(instance);
	freerdp_client_stop(context);
	callback(s, gOnEnd, end, 0);
	(*gVm)->DetachCurrentThread(gVm);
	return NULL;
}

/* What Rdp.kt calls */

static void copy(JNIEnv* env, jstring from, char* to, size_t room)
{
	const char* text = (*env)->GetStringUTFChars(env, from, NULL);
	strlcpy(to, text ? text : "", room);
	if (text)
		(*env)->ReleaseStringUTFChars(env, from, text);
}

static void destroy(JNIEnv* env, Session* s)
{
	if (s->context)
		freerdp_client_context_free(s->context);
	if (s->window)
		ANativeWindow_release(s->window);
	if (s->wake)
		CloseHandle(s->wake);
	if (s->listener)
		(*env)->DeleteGlobalRef(env, s->listener);
	free(s->events);
	pthread_mutex_destroy(&s->lock);
	pthread_mutex_destroy(&s->paceLock);
	free(s);
}

JNIEXPORT jlong JNICALL Java_org_kde_kdeconnect_plugins_laptopscreen_Rdp_open(JNIEnv* env, jclass type, jstring home,
                                                                             jstring socketPath, jstring user,
                                                                             jstring password, jstring fingerprint,
                                                                             jint width, jint height, jobject listener)
{
	(void)type;
	char text[512];
	copy(env, home, text, sizeof(text));
	if ((*env)->ExceptionCheck(env))
		return 0;
	setenv("HOME", text, 1); /* FreeRDP refuses to start without a home */

	Session* s = calloc(1, sizeof(Session));
	if (!s)
		return 0;
	pthread_mutex_init(&s->lock, NULL);
	pthread_mutex_init(&s->paceLock, NULL);
	paceStart(&s->pace);
	s->wake = CreateEvent(NULL, TRUE, FALSE, NULL);
	s->listener = (*env)->NewGlobalRef(env, listener);
	copy(env, fingerprint, s->fingerprint, sizeof(s->fingerprint));

	RDP_CLIENT_ENTRY_POINTS entry = { .Version = RDP_CLIENT_INTERFACE_VERSION,
		                              .Size = sizeof(RDP_CLIENT_ENTRY_POINTS_V1),
		                              .ContextSize = sizeof(Context),
		                              .ClientNew = clientNew };
	s->context = freerdp_client_context_new(&entry);
	if (!s->context || !s->wake || !s->listener)
	{
		destroy(env, s);
		return 0;
	}
	((Context*)s->context)->session = s;

	rdpSettings* settings = s->context->settings;
	BOOL ok = TRUE;
	copy(env, socketPath, text, sizeof(text));
	ok &= text[0] == '/' && freerdp_settings_set_string(settings, FreeRDP_ServerHostname, text);
	copy(env, user, text, sizeof(text));
	ok &= freerdp_settings_set_string(settings, FreeRDP_Username, text);
	copy(env, password, text, sizeof(text));
	ok &= freerdp_settings_set_string(settings, FreeRDP_Password, text);
	OPENSSL_cleanse(text, sizeof(text));
	ok &= freerdp_settings_set_uint32(settings, FreeRDP_DesktopWidth, (UINT32)width);
	ok &= freerdp_settings_set_uint32(settings, FreeRDP_DesktopHeight, (UINT32)height);
	ok &= freerdp_settings_set_uint32(settings, FreeRDP_ColorDepth, 32);
	ok &= freerdp_settings_set_uint32(settings, FreeRDP_ConnectionType, CONNECTION_TYPE_LAN);
	static const struct
	{
		FreeRDP_Settings_Keys_Bool key;
		BOOL value;
	} switches[] = {
		{ FreeRDP_ExternalCertificateManagement, TRUE },
		{ FreeRDP_NlaSecurity, TRUE },
		{ FreeRDP_TlsSecurity, FALSE },
		{ FreeRDP_RdpSecurity, FALSE },
		{ FreeRDP_SupportGraphicsPipeline, TRUE },
		{ FreeRDP_GfxH264, TRUE },
		{ FreeRDP_GfxAVC444, FALSE },
		{ FreeRDP_GfxAVC444v2, FALSE },
		{ FreeRDP_MultiTouchInput, TRUE },
		{ FreeRDP_UnicodeInput, TRUE },
		{ FreeRDP_NetworkAutoDetect, TRUE },
		{ FreeRDP_SupportHeartbeatPdu, FALSE },
		{ FreeRDP_SupportMultitransport, FALSE },
		{ FreeRDP_DeviceRedirection, FALSE },
		{ FreeRDP_AudioPlayback, FALSE },
		/* The server mounts a folder for its clipboard, which ends it in the private network */
		{ FreeRDP_RedirectClipboard, FALSE },
		{ FreeRDP_AutoReconnectionEnabled, FALSE },
	};
	for (size_t i = 0; i < sizeof(switches) / sizeof(switches[0]); i++)
		ok &= freerdp_settings_set_bool(settings, switches[i].key, switches[i].value);

	if (!ok || (*env)->ExceptionCheck(env) || pthread_create(&s->thread, NULL, run, s) != 0)
	{
		destroy(env, s);
		return 0;
	}
	return (jlong)(intptr_t)s;
}

static void push(Session* s, Event e)
{
	pthread_mutex_lock(&s->lock);
	Event* last = s->count ? &s->events[s->count - 1] : NULL;
	const bool move = (e.kind == KIND_TOUCH && e.a == FREERDP_TOUCH_MOTION) || (e.kind == KIND_MOUSE && e.a == PTR_FLAGS_MOVE);
	if (move && last && last->kind == e.kind && last->a == e.a && last->b == e.b)
	{
		*last = e; /* only the newest position matters, or a slow link lags behind the finger */
	}
	else
	{
		if (s->count == s->room)
		{
			const size_t room = s->room ? 2 * s->room : 64;
			Event* bigger = realloc(s->events, room * sizeof(Event));
			if (bigger)
			{
				s->events = bigger;
				s->room = room;
			}
		}
		if (s->count < s->room)
			s->events[s->count++] = e;
	}
	SetEvent(s->wake);
	pthread_mutex_unlock(&s->lock);
}

JNIEXPORT void JNICALL Java_org_kde_kdeconnect_plugins_laptopscreen_Rdp_surface(JNIEnv* env, jclass type, jlong handle,
                                                                               jobject surface)
{
	(void)type;
	Session* s = (Session*)(intptr_t)handle;
	ANativeWindow* window = surface ? ANativeWindow_fromSurface(env, surface) : NULL;
	pthread_mutex_lock(&s->lock);
	ANativeWindow* old = s->window;
	s->window = window;
	pthread_mutex_unlock(&s->lock);
	if (old)
		ANativeWindow_release(old);
	if (window)
		push(s, (Event){ .kind = KIND_REPAINT });
}

JNIEXPORT void JNICALL Java_org_kde_kdeconnect_plugins_laptopscreen_Rdp_send(JNIEnv* env, jclass type, jlong handle,
                                                                            jint kind, jint a, jint b, jint x, jint y)
{
	(void)env;
	(void)type;
	push((Session*)(intptr_t)handle, (Event){ kind, a, b, x, y });
}

/** Waits for the connection to be gone, so not on the main thread. The handle is invalid afterwards. */
JNIEXPORT void JNICALL Java_org_kde_kdeconnect_plugins_laptopscreen_Rdp_close(JNIEnv* env, jclass type, jlong handle)
{
	(void)type;
	Session* s = (Session*)(intptr_t)handle;
	atomic_store(&s->closing, true);
	freerdp_abort_connect_context(s->context);
	SetEvent(s->wake);
	pthread_join(s->thread, NULL);
	destroy(env, s);
}

jint winpr_JNI_OnLoad(JavaVM* vm, void* reserved); /* FreeRDP's own, renamed by build.sh */

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* reserved)
{
	winpr_JNI_OnLoad(vm, reserved);
	JNIEnv* env;
	gVm = vm;
	if ((*vm)->GetEnv(vm, (void**)&env, JNI_VERSION_1_6) != JNI_OK)
		return -1;
	jclass listener = (*env)->FindClass(env, "org/kde/kdeconnect/plugins/laptopscreen/Rdp$Listener");
	if (!listener)
		return -1;
	gOnSize = (*env)->GetMethodID(env, listener, "onSize", "(II)V");
	gOnPicture = (*env)->GetMethodID(env, listener, "onPicture", "(II)V");
	gOnEnd = (*env)->GetMethodID(env, listener, "onEnd", "(II)V");
	gOnLine = (*env)->GetMethodID(env, listener, "onLine", "(II)V");
	return gOnSize && gOnPicture && gOnEnd && gOnLine ? JNI_VERSION_1_6 : -1;
}
