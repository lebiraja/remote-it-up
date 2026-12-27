/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "mirrorprocess.h"

#include <QDeadlineTimer>
#include <QThread>

#include <csignal>
#include <sys/resource.h>
#ifdef Q_OS_LINUX
#include <sched.h>
#include <sys/syscall.h>
#include <unistd.h>
#endif

static const int CLOSE_MS = 1500; // what scrcpy gets to close properly

MirrorProcess::MirrorProcess(const QString &script, const QString &mode, const QString &address, const QString &turn, QObject *parent)
    : QProcess(parent)
{
    QStringList args;
    if (isWebcam(mode)) {
        args << QStringLiteral("--web") << QStringLiteral("--camera-facing=") + mode << QStringLiteral("--turn=") + turn;
    } else {
        setStandardInputFile(QProcess::nullDevice());
    }
    if (!address.isEmpty()) {
        args << QStringLiteral("--at=") + address;
    }
    setProgram(script);
    setArguments(args);
    setProcessChannelMode(QProcess::MergedChannels);
    // A session of its own, so that stop() can reach scrcpy as well as the script
    setUnixProcessParameters(UnixProcessFlag::CreateNewSession | UnixProcessFlag::CloseFileDescriptors);

#ifdef Q_OS_LINUX
    // The service runs at the lowest priority (CachyOS' ananicy rules set that). Picture and sound cannot.
    setChildProcessModifier([] {
        const sched_param none{};
        ::sched_setscheduler(0, SCHED_OTHER, &none);
        ::setpriority(PRIO_PROCESS, 0, 0);
        ::syscall(SYS_ioprio_set, 1 /* this process */, 0, 0 /* no class of its own: follows the priority */);
    });
#endif

    connect(this, &QProcess::started, this, [this] {
        m_group = processId();
    });
    connect(this, &QProcess::finished, this, [this](int code, QProcess::ExitStatus status) {
        const QString output = QString::fromUtf8(readAll());
        endGroup();
        Q_EMIT ended(code == 0 && status == NormalExit ? QString() : reason(output));
    });
    connect(this, &QProcess::errorOccurred, this, [this](QProcess::ProcessError error) {
        if (error == FailedToStart) {
            Q_EMIT ended(errorString());
        }
    });
}

MirrorProcess::~MirrorProcess()
{
    stop();
}

void MirrorProcess::showCamera(const QString &camera, const QString &turn)
{
    write(QStringLiteral("%1 %2\n").arg(camera, turn).toLatin1());
}

void MirrorProcess::stop()
{
    disconnect(this, &QProcess::finished, this, nullptr);
    if (state() == NotRunning) {
        return;
    }
    waitForStarted(1000);
    endGroup();
    waitForFinished(1000);
}

void MirrorProcess::endGroup()
{
    const auto group = static_cast<pid_t>(m_group);
    m_group = 0;
    if (group <= 0 || ::kill(-group, SIGTERM) != 0) {
        return;
    }
    // The script ends at once, so waiting for that says nothing about scrcpy
    const QDeadlineTimer deadline(CLOSE_MS);
    while (!deadline.hasExpired()) {
        if (state() != NotRunning) {
            waitForFinished(20); // also collects the script, which would count as alive otherwise
        } else {
            QThread::msleep(20);
        }
        if (::kill(-group, 0) != 0) {
            return;
        }
    }
    ::kill(-group, SIGKILL);
}

bool MirrorProcess::isMode(const QString &mode)
{
    return mode == QLatin1String("screen") || mode == QLatin1String("back") || mode == QLatin1String("front");
}

QString MirrorProcess::reason(const QString &output)
{
    static const QLatin1String prefix("mirrored: ");
    static const QLatin1String scrcpyError("ERROR: ");
    QStringList found;
    QString cause;
    const auto lines = output.split(QLatin1Char('\n'));
    for (const QString &line : lines) {
        if (line.startsWith(prefix)) {
            found = {line.mid(prefix.size())};
        } else if (!found.isEmpty() && line.startsWith(QLatin1String("  ")) && !line.trimmed().isEmpty()) {
            found << line.trimmed();
        } else if (line.startsWith(scrcpyError)) {
            cause = line.mid(scrcpyError.size());
        }
    }
    if (!found.isEmpty() && !cause.isEmpty()) {
        found.insert(1, cause);
    }
    return found.join(QLatin1Char('\n'));
}

#include "moc_mirrorprocess.cpp"
