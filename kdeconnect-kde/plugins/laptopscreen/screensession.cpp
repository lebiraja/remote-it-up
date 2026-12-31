/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "screensession.h"

#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QRandomGenerator>

#include <sched.h>
#include <sys/resource.h>
#include <sys/syscall.h>
#include <unistd.h>

static ScreenSession *s_current = nullptr;
static const QString USER = QStringLiteral("phone");

static QString randomText()
{
    quint32 bytes[8];
    QRandomGenerator::system()->fillRange(bytes);
    return QString::fromLatin1(QByteArray(reinterpret_cast<const char *>(bytes), sizeof(bytes)).toHex());
}

ScreenSession::ScreenSession(const QString &helper, const Setup &setup, QObject *parent)
    : QObject(parent)
    , m_helper(helper)
    , m_setup(setup)
    , m_id(randomText())
{
    Q_ASSERT(!s_current);
    s_current = this;
    for (QTimer *timer : {&m_back, &m_away}) {
        timer->setSingleShot(true);
        timer->setInterval(BACK_MS);
        connect(timer, &QTimer::timeout, this, [this] {
            end(QStringLiteral("lost"));
        });
    }
}

ScreenSession::~ScreenSession()
{
    end(QStringLiteral("stopped"));
}

ScreenSession *ScreenSession::current()
{
    return s_current;
}

void ScreenSession::start(const QHostAddress &local, const QHostAddress &phone)
{
    m_local = local;
    m_phone = phone;
    launch();
}

void ScreenSession::launch()
{
    m_password = randomText();
    m_fingerprint.clear();
    m_process = new QProcess(this);
    m_process->setProgram(m_helper);
    m_process->setProcessChannelMode(QProcess::ForwardedErrorChannel);
    m_process->setUnixProcessParameters(QProcess::UnixProcessFlag::CloseFileDescriptors);
    m_process->setChildProcessModifier([] {
        // The service may run at the lowest priority. A picture cannot.
        const sched_param none{};
        ::sched_setscheduler(0, SCHED_OTHER, &none);
        ::setpriority(PRIO_PROCESS, 0, 0);
        ::syscall(SYS_ioprio_set, 1 /* this process */, 0, 0);
    });
    connect(m_process, &QProcess::readyReadStandardOutput, this, &ScreenSession::read);
    connect(m_process, &QProcess::errorOccurred, this, [this](QProcess::ProcessError error) {
        if (error == QProcess::FailedToStart) {
            end(QStringLiteral("server-failed"));
        }
    });
    connect(m_process, &QProcess::finished, this, [this, process = m_process] {
        read();
        if (m_process == process) {
            end(QStringLiteral("server-failed")); // it says why, unless it crashed
        }
    });
    m_process->start();

    const QJsonObject setup{
        {QStringLiteral("server"), QJsonArray::fromStringList(m_setup.server)},
        {QStringLiteral("certificate"), QString::fromLatin1(m_setup.laptop.toPem())},
        {QStringLiteral("key"), QString::fromLatin1(m_setup.key.toPem())},
        {QStringLiteral("phone"), QString::fromLatin1(m_setup.phone.toPem())},
        {QStringLiteral("user"), USER},
        {QStringLiteral("password"), m_password},
    };
    m_process->write(QJsonDocument(setup).toJson(QJsonDocument::Compact) + '\n');
}

void ScreenSession::reopen(const QHostAddress &local, const QHostAddress &phone)
{
    m_local = local;
    m_phone = phone;
    m_away.stop();
    if (m_over || m_fingerprint.isEmpty()) {
        return; // still starting: the door opens by itself
    }
    if (++m_returns > MAX_RETURNS) {
        end(QStringLiteral("lost"));
        return;
    }
    m_back.stop(); // the gate has its own limit
    setLive(false);
    m_process->write("open " + m_local.toString().toLatin1() + ' ' + m_phone.toString().toLatin1() + '\n');
}

void ScreenSession::phoneAway()
{
    m_away.start();
}

void ScreenSession::phoneBack()
{
    m_away.stop();
}

void ScreenSession::setLive(bool live)
{
    if (std::exchange(m_live, live) != live) {
        Q_EMIT liveChanged(live);
    }
}

void ScreenSession::read()
{
    while (!m_over && m_process && m_process->canReadLine()) {
        const QString line = QString::fromUtf8(m_process->readLine()).trimmed();
        const QString word = line.section(QLatin1Char(' '), 0, 0);
        const QString rest = line.section(QLatin1Char(' '), 1);
        if (word == QLatin1String("ready")) {
            m_fingerprint = rest;
            m_process->write("open " + m_local.toString().toLatin1() + ' ' + m_phone.toString().toLatin1() + '\n');
        } else if (word == QLatin1String("open")) {
            Q_EMIT opened({static_cast<quint16>(rest.toUInt()), USER, m_password, m_fingerprint});
        } else if (word == QLatin1String("connected")) {
            setLive(true);
        } else if (word == QLatin1String("lost")) {
            setLive(false);
            m_back.start();
        } else if (word == QLatin1String("closed")) {
            end(QStringLiteral("lost"));
        } else if (word == QLatin1String("refused")) {
            Q_EMIT refused(rest);
        } else if (word == QLatin1String("failed")) {
            if (rest == QLatin1String("server-ended") && !m_restarted) {
                // Once, with a new password and certificate. The phone is told like at the start.
                m_restarted = true;
                setLive(false);
                m_back.stop();
                m_process->disconnect(this);
                m_process->closeWriteChannel();
                connect(m_process, &QProcess::finished, m_process, &QObject::deleteLater);
                launch();
                return;
            }
            end(rest == QLatin1String("port") ? rest : QStringLiteral("server-failed"));
        }
    }
}

void ScreenSession::end(const QString &reason)
{
    if (std::exchange(m_over, true)) {
        return;
    }
    s_current = nullptr;
    m_back.stop();
    m_away.stop();
    if (m_process) {
        m_process->disconnect(this);
        // It ends when its input does, and takes the server with it
        m_process->closeWriteChannel();
        if (m_process->state() != QProcess::NotRunning && !m_process->waitForFinished(2500)) {
            m_process->kill();
            m_process->waitForFinished(1000);
        }
    }
    setLive(false);
    Q_EMIT ended(reason);
    deleteLater();
}

#include "moc_screensession.cpp"
