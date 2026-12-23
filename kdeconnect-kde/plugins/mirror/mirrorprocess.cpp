/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "mirrorprocess.h"

#include <csignal>

MirrorProcess::MirrorProcess(const QString &script, const QString &mode, const QString &address, QObject *parent)
    : QProcess(parent)
{
    QStringList args;
    if (isWebcam(mode)) {
        args << QStringLiteral("--web") << QStringLiteral("--camera-facing=") + mode;
    }
    if (!address.isEmpty()) {
        args << QStringLiteral("--at=") + address;
    }
    setProgram(script);
    setArguments(args);
    setStandardInputFile(QProcess::nullDevice());
    setProcessChannelMode(QProcess::MergedChannels);
    // A session of its own, so that stop() can reach scrcpy as well as the script
    setUnixProcessParameters(UnixProcessFlag::CreateNewSession | UnixProcessFlag::CloseFileDescriptors);

    connect(this, &QProcess::finished, this, [this](int code, QProcess::ExitStatus status) {
        const QString output = QString::fromUtf8(readAll());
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

void MirrorProcess::stop()
{
    disconnect(this, &QProcess::finished, this, nullptr);
    if (state() == NotRunning) {
        return;
    }
    waitForStarted(1000);
    const auto group = static_cast<pid_t>(processId());
    if (group <= 0) {
        return;
    }
    ::kill(-group, SIGTERM);
    if (!waitForFinished(2000)) {
        ::kill(-group, SIGKILL);
        waitForFinished(1000);
    }
}

bool MirrorProcess::isMode(const QString &mode)
{
    return mode == QLatin1String("screen") || mode == QLatin1String("back") || mode == QLatin1String("front");
}

QString MirrorProcess::reason(const QString &output)
{
    static const QLatin1String prefix("mirrored: ");
    QStringList found;
    const auto lines = output.split(QLatin1Char('\n'));
    for (const QString &line : lines) {
        if (line.startsWith(prefix)) {
            found = {line.mid(prefix.size())};
        } else if (!found.isEmpty() && line.startsWith(QLatin1String("  ")) && !line.trimmed().isEmpty()) {
            found << line.trimmed();
        }
    }
    return found.join(QLatin1Char('\n'));
}

#include "moc_mirrorprocess.cpp"
