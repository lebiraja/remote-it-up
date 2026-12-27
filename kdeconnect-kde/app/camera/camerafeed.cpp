/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "camerafeed.h"

#include <QDir>
#include <QElapsedTimer>
#include <QFile>
#include <QVideoFrame>
#include <QVideoFrameFormat>

#include <algorithm>
#include <cerrno>
#include <cstring>
#include <fcntl.h>
#include <linux/videodev2.h>
#include <poll.h>
#include <sys/ioctl.h>
#include <unistd.h>
#include <utility>

using namespace Qt::StringLiterals;

namespace
{
constexpr int RETRY_MS = 150;
constexpr int SILENCE_MS = 1000;

/** Opens the webcam if something is writing to it. Returns -1 otherwise. */
int openCamera(const QByteArray &path, v4l2_pix_format &format)
{
    const int fd = ::open(path.constData(), O_RDWR | O_NONBLOCK | O_CLOEXEC);
    if (fd < 0) {
        return -1;
    }
    v4l2_capability caps{};
    v4l2_format current{};
    current.type = V4L2_BUF_TYPE_VIDEO_CAPTURE;
    if (::ioctl(fd, VIDIOC_QUERYCAP, &caps) == 0 && (caps.device_caps & V4L2_CAP_VIDEO_CAPTURE) != 0 && ::ioctl(fd, VIDIOC_G_FMT, &current) == 0
        && current.fmt.pix.pixelformat == V4L2_PIX_FMT_YUV420 && current.fmt.pix.sizeimage > 0) {
        format = current.fmt.pix;
        return fd;
    }
    ::close(fd);
    return -1;
}

QVideoFrame toFrame(const QByteArray &data, const v4l2_pix_format &format)
{
    const int width = format.width;
    const int height = format.height;
    const int stride = format.bytesperline > 0 ? int(format.bytesperline) : width;
    const int planes[3][3] = {{stride, width, height}, {stride / 2, width / 2, height / 2}, {stride / 2, width / 2, height / 2}};
    if (data.size() < qsizetype(stride) * height * 3 / 2) {
        return {};
    }
    QVideoFrameFormat videoFormat(QSize(width, height), QVideoFrameFormat::Format_YUV420P);
    videoFormat.setColorSpace(QVideoFrameFormat::ColorSpace_BT709);
    videoFormat.setColorRange(QVideoFrameFormat::ColorRange_Video);
    QVideoFrame frame(videoFormat);
    if (!frame.map(QVideoFrame::WriteOnly)) {
        return {};
    }
    const char *from = data.constData();
    for (int plane = 0; plane < 3; ++plane) {
        const auto [sourceStride, bytes, rows] = planes[plane];
        uchar *to = frame.bits(plane);
        for (int row = 0; row < rows; ++row) {
            std::memcpy(to, from, bytes);
            to += frame.bytesPerLine(plane);
            from += sourceStride;
        }
    }
    frame.unmap();
    return frame;
}
}

CameraFeed::CameraFeed(QObject *parent)
    : QObject(parent)
{
}

CameraFeed::~CameraFeed()
{
    setRunning(false);
}

bool CameraFeed::running() const
{
    return m_thread != nullptr;
}

bool CameraFeed::live() const
{
    return m_live;
}

void CameraFeed::setRunning(bool running)
{
    if (running == this->running() || (running && !m_sink)) {
        return;
    }
    if (running) {
        m_stop = std::make_shared<std::atomic_bool>(false);
        m_thread.reset(QThread::create([this, stop = m_stop, sink = m_sink.data()] {
            read(stop, sink);
        }));
        m_thread->start();
    } else {
        *m_stop = true;
        m_thread->wait();
        m_thread.reset();
        setLive(false);
        setBusy(false);
    }
    Q_EMIT runningChanged();
}

void CameraFeed::setLive(bool live)
{
    if (m_live != live) {
        m_live = live;
        Q_EMIT liveChanged();
    }
}

bool CameraFeed::busy() const
{
    return m_busy;
}

void CameraFeed::setBusy(bool busy)
{
    if (m_busy != busy) {
        m_busy = busy;
        Q_EMIT busyChanged();
    }
}

QString CameraFeed::findDevice(const QString &sysfs)
{
    const QString chosen = qEnvironmentVariable("REMOTEITUP_CAMERA");
    if (!chosen.isEmpty()) {
        return chosen;
    }
    const auto nodes = QDir(sysfs).entryList({u"video*"_s});
    for (const QString &node : nodes) {
        QFile name(sysfs + u'/' + node + u"/name"_s);
        if (name.open(QIODevice::ReadOnly) && name.readAll().trimmed() == "mirrored-cam") {
            return u"/dev/"_s + node;
        }
    }
    return {};
}

/** Runs in its own thread until @p stop is set. */
void CameraFeed::read(const std::shared_ptr<std::atomic_bool> &stop, QVideoSink *sink)
{
    const auto tell = [this, stop](bool live, bool busy = false) {
        QMetaObject::invokeMethod(this, [this, stop, live, busy] {
            if (!*stop) {
                setLive(live);
                setBusy(busy);
            }
        });
    };
    bool busy = false;
    while (!*stop) {
        v4l2_pix_format format{};
        const int fd = openCamera(QFile::encodeName(findDevice()), format);
        if (fd < 0) {
            if (std::exchange(busy, false)) {
                tell(false);
            }
            QThread::msleep(RETRY_MS);
            continue;
        }
        QByteArray data(format.sizeimage, Qt::Uninitialized);
        int silence = 0;
        bool live = false;
        while (!*stop && silence < SILENCE_MS) {
            // Reading comes first: the driver reports new pictures only to those who have read one
            const ssize_t size = ::read(fd, data.data(), data.size());
            if (size < 0 && (errno == EAGAIN || errno == EINTR)) {
                QElapsedTimer waited;
                waited.start();
                pollfd waiting{fd, POLLIN, 0};
                if (::poll(&waiting, 1, RETRY_MS) != 0) {
                    QThread::msleep(2);
                }
                silence += std::max<int>(1, waited.elapsed());
                continue;
            }
            if (size < 0 && errno == EBUSY && !std::exchange(busy, true)) {
                tell(false, true);
            }
            const QVideoFrame frame = size == data.size() ? toFrame(data, format) : QVideoFrame();
            if (!frame.isValid()) {
                break;
            }
            silence = 0;
            sink->setVideoFrame(frame);
            if (!live) {
                live = true;
                busy = false;
                tell(true);
            }
        }
        ::close(fd);
        if (live) {
            tell(false);
        }
        if (!*stop) {
            QThread::msleep(RETRY_MS);
        }
    }
}

#include "moc_camerafeed.cpp"
