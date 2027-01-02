/**
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#pragma once

#include <QDeadlineTimer>
#include <QDir>
#include <QHash>
#include <QLocalServer>
#include <QPointer>
#include <QTimer>

#include <functional>

#include "backends/linkprovider.h"

class AwayDeviceLink;
class AwayDoor;
class LaptopState;

/**
 * The phone on another network. The carrier (away/carrier) holds the line and the encryption. It gives
 * this one the plain stream of the paired phone. Here is decided what the phone may do, and when.
 * The link exists for KDE Connect only after the phone's owner gave a fingerprint.
 * See docs/away/architecture.md and docs/away/protocol.md.
 */
class KDECONNECTCORE_EXPORT AwayLinkProvider : public LinkProvider
{
    Q_OBJECT
    Q_CLASSINFO("D-Bus Interface", "org.kde.kdeconnect.away")
    Q_PROPERTY(bool configured READ configured NOTIFY changed)
    Q_PROPERTY(bool enabled READ enabled NOTIFY changed)
    Q_PROPERTY(QString state READ state NOTIFY changed)
    Q_PROPERTY(QString deviceName READ deviceName NOTIFY changed)
    Q_PROPERTY(bool open READ open NOTIFY changed)
    Q_PROPERTY(qlonglong since READ since NOTIFY changed)

public:
    /** @p test: nothing outside of this process is touched, such as systemd or the lock */
    explicit AwayLinkProvider(bool test = false);
    ~AwayLinkProvider() override;

    static AwayLinkProvider *instance();

    QString id() const override
    {
        return QStringLiteral("AwayLinkProvider");
    }

    QString displayName() const override;

    int priority() override
    {
        return 15; // after LAN, before Bluetooth
    }

    void enable() override;
    void disable() override;

    bool configured() const;
    bool enabled() const;
    QString state() const;
    QString deviceName() const;
    bool open() const;
    qlonglong since() const;

    /** The subdomain, empty if `remote-it-up-away setup` was not run yet */
    QString host() const;
    /** What Cloudflare signed for the phone, empty while it has not */
    QByteArray phoneCertificate() const;
    bool knows(const QString &deviceId) const;
    bool knows(const QString &deviceId, const QByteArray &key) const;
    /** From now on this phone with this key may come in. Only after somebody at this laptop allowed it. */
    bool accept(const QString &deviceId, const QByteArray &key, const QByteArray &request);
    void forget();

    LaptopState *laptop() const
    {
        return m_laptop;
    }

    /** The phone may open a stream to this port of the laptop, once. */
    void offer(quint16 port, const QString &kind, int seconds);
    /** Calls back with a local port that leads to this @p port of the phone, or with 0. */
    void reach(quint16 port, const QString &kind, QObject *context, const std::function<void(quint16)> &then);

public Q_SLOTS:
    void onStart() override;
    void onStop() override;
    void onNetworkChange() override;
    void onLinkDestroyed(const QString &deviceId, DeviceLink *oldPtr) override;

    Q_SCRIPTABLE void setEnabled(bool enabled);
    Q_SCRIPTABLE void hangUp();

Q_SIGNALS:
    Q_SCRIPTABLE void changed();

private:
    void welcome(QLocalSocket *socket);
    void control(QLocalSocket *socket);
    void heard(const QByteArray &line);
    void order(const QJsonObject &what);
    void begin(QLocalSocket *socket, const QString &deviceId);
    void opened(const DeviceInfo &phone);
    void bye(const QString &why);
    void finish(bool mayReturn);
    void endSession();
    void closeSession();
    void checkNear();
    void checkUse(qint64 bytes);
    void stayAwake();
    void setState(const QString &state);
    void unit(const QString &method);

    QJsonObject settings() const;
    QString device() const;
    QByteArray key() const;

    const bool m_test;
    const QDir m_folder;
    LaptopState *m_laptop = nullptr;
    QLocalServer m_server;
    QPointer<QLocalSocket> m_control;
    QPointer<AwayDoor> m_door;
    QPointer<AwayDeviceLink> m_link;
    QString m_state;
    qlonglong m_since = 0;

    struct Waiting {
        QPointer<QObject> context;
        std::function<void(quint16)> then;
    };
    QHash<int, Waiting> m_waiting;
    int m_nextId = 1;

    // From one fingerprint to the next
    bool m_session = false;
    QTimer m_sessionEnd; // at most this long
    QTimer m_return; // a lost phone may come back until then
    QDeadlineTimer m_unused;
    qint64 m_lastBytes = 0;
    bool m_wasLocked = false;
    bool m_lockAfter = false;

    uint m_awake = 0;
    bool m_awakeAsked = false;
};
