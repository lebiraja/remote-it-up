/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "backends/bluetooth/bluetoothdevicelink.h"
#include "backends/bluetooth/connectionmultiplexer.h"
#include "backends/bluetooth/multiplexchannel.h"
#include "backends/linkprovider.h"
#include "core/filetransferjob.h"
#include "core/networkpacket.h"

#include <QBluetoothSocket>
#include <QFile>
#include <QPointer>
#include <QSignalSpy>
#include <QStandardPaths>
#include <QTemporaryDir>
#include <QTest>
#include <QtEndian>

using namespace Qt::StringLiterals;

enum Message : char { Version = 0, OpenChannel = 1, CloseChannel = 2, Read = 3, Write = 4 };

/** The phone's end of a Bluetooth connection, without Bluetooth */
class FakeSocket : public QBluetoothSocket
{
    Q_OBJECT
public:
    explicit FakeSocket(QObject *parent = nullptr)
        : QBluetoothSocket(QBluetoothServiceInfo::RfcommProtocol, parent)
    {
        QIODevice::open(QIODevice::ReadWrite);
    }
    ~FakeSocket() override
    {
        close();
    }
    void close() override
    {
        QIODevice::close();
    }
    qint64 bytesAvailable() const override
    {
        return m_in.size() + QIODevice::bytesAvailable();
    }
    void receive(Message type, const QByteArray &uuid, const QByteArray &data = {})
    {
        QByteArray header(3, type);
        qToBigEndian<quint16>(data.size(), header.data() + 1);
        m_in += header + uuid + data;
        Q_EMIT readyRead();
    }
    /** The id of the channel that the laptop opened last, or of the default channel */
    QByteArray channel(Message type) const
    {
        QByteArray id;
        for (qsizetype i = 0; i + 19 <= m_out.size(); i += 19 + qFromBigEndian<quint16>(m_out.constData() + i + 1)) {
            if (m_out[i] == type) {
                id = m_out.mid(i + 3, 16);
            }
        }
        return id;
    }
    QByteArray m_out;

protected:
    qint64 readData(char *data, qint64 size) override
    {
        const qint64 count = qMin<qint64>(size, m_in.size());
        memcpy(data, m_in.constData(), count);
        m_in.remove(0, count);
        return count;
    }
    qint64 writeData(const char *data, qint64 size) override
    {
        m_out.append(data, size);
        return size;
    }

private:
    QByteArray m_in;
};

/** BluetoothDeviceLink only keeps its provider as a parent */
class Provider : public LinkProvider
{
    Q_OBJECT
public:
    QString id() const override
    {
        return u"BluetoothLinkProvider"_s;
    }
    QString displayName() const override
    {
        return u"Bluetooth"_s;
    }
    int priority() override
    {
        return 10;
    }
    void enable() override { }
    void disable() override { }
    void onStart() override { }
    void onStop() override { }
    void onNetworkChange() override { }
    void onLinkDestroyed(const QString &, DeviceLink *) override { }

    BluetoothDeviceLink *link(const DeviceInfo &info, ConnectionMultiplexer *multiplexer, const QSharedPointer<MultiplexChannel> &channel)
    {
        return new BluetoothDeviceLink(info, this, multiplexer, channel);
    }
};

static QByteArray number(quint16 value)
{
    QByteArray bytes(2, 0);
    qToBigEndian(value, bytes.data());
    return bytes;
}

class BluetoothLinkTest : public QObject
{
    Q_OBJECT

    /** A connection as it is after both sides said hello */
    struct Connection {
        QObject owner; // stands in for the part of the provider that goes away before sleep
        QPointer<FakeSocket> socket = new FakeSocket(&owner);
        QPointer<ConnectionMultiplexer> multiplexer = new ConnectionMultiplexer(socket);
        QSharedPointer<MultiplexChannel> channel{multiplexer->getDefaultChannel().release()};
        QByteArray id;

        Connection()
        {
            QCoreApplication::processEvents();
            id = socket->channel(Read);
            socket->receive(Version, QByteArray(16, 0), number(1) + number(1));
            socket->receive(Read, id, number(4096));
        }
        ~Connection()
        {
            delete multiplexer;
            channel.reset();
        }
    };

private Q_SLOTS:
    void initTestCase()
    {
        QStandardPaths::setTestModeEnabled(true);
    }

    void talks()
    {
        Connection c;
        c.channel->write("hello\n");
        QTRY_VERIFY(c.socket->m_out.endsWith("hello\n"));
        c.socket->receive(Write, c.id, "hi\n");
        QCOMPARE(c.channel->readLine(), "hi\n");
    }

    /** The laptop sleeps: the socket goes away first. The next message used to crash the service. */
    void aLostSocketClosesTheChannel()
    {
        Connection c;
        QSignalSpy closing(c.channel.data(), &QIODevice::aboutToClose);
        c.channel->write("still in the queue\n");
        delete c.socket;
        c.channel->write("sent after waking up\n");
        QTRY_COMPARE(closing.count(), 1);
        QVERIFY(!c.multiplexer->isOpen());
        QVERIFY(c.multiplexer->address().isNull());
        c.multiplexer->newChannel();
        c.multiplexer->close();
    }

    void theSocketGoesWithTheConnection()
    {
        Connection c;
        delete c.multiplexer;
        QCoreApplication::sendPostedEvents(nullptr, QEvent::DeferredDelete);
        QVERIFY(!c.socket);
    }

    /** It used to stay, and swallow every message sent over it */
    void aLinkCutInTheMiddleOfAMessageGoesAway()
    {
        Provider provider;
        auto c = std::make_unique<Connection>();
        DeviceInfo info(u"phone"_s, QSslCertificate(), u"Phone"_s, DeviceType::Phone);
        QPointer<BluetoothDeviceLink> link = provider.link(info, c->multiplexer, c->channel);
        c->socket->receive(Write, c->id, "{\"type\":\"kdeconn");
        Q_EMIT c->socket->disconnected();
        QTRY_VERIFY(!link);
        QVERIFY(!c->multiplexer);
    }

    void aDownloadCutShortEnds_data()
    {
        QTest::addColumn<QByteArray>("arrived");
        QTest::newRow("before it began") << QByteArray();
        QTest::newRow("halfway") << QByteArray("12345");
    }
    void aDownloadCutShortEnds()
    {
        QFETCH(QByteArray, arrived);
        QTemporaryDir dir;
        Connection c;
        NetworkPacket np(u"kdeconnect.notification"_s);
        np.setPayload(c.channel, 10);
        const QString path = dir.filePath(u"icon"_s);
        FileTransferJob *job = np.createPayloadTransferJob(QUrl::fromLocalFile(path));
        QSignalSpy result(job, &KJob::result);
        int error = 0;
        connect(job, &KJob::result, this, [&error](KJob *job) {
            error = job->error();
        });
        job->start();
        if (!arrived.isEmpty()) {
            c.socket->receive(Write, c.id, arrived);
        }
        QTest::qWait(50);
        QCOMPARE(result.count(), 0);
        Q_EMIT c.socket->disconnected();
        QTRY_COMPARE_WITH_TIMEOUT(result.count(), 1, 3000);
        QVERIFY(error != 0);
        QVERIFY(!QFile::exists(path));
    }

    void aFileThatCannotBeReadIsNotOffered()
    {
        Provider provider;
        Connection c;
        DeviceInfo info(u"phone"_s, QSslCertificate(), u"Phone"_s, DeviceType::Phone);
        auto link = provider.link(info, c.multiplexer, c.channel);
        NetworkPacket np(u"kdeconnect.notification"_s, {{u"title"_s, u"Hello"_s}});
        np.setPayload(QSharedPointer<QIODevice>(new QFile(u"/nonexistent/icon.png"_s)), 10);
        QVERIFY(link->sendPacket(np)); // the message itself still matters
        QTRY_VERIFY(c.socket->m_out.contains("Hello"));
        QVERIFY(!c.socket->m_out.contains("payloadTransferInfo\":{\"uuid"));
        delete link;
    }

    void sendsAFileThatIsAlreadyOpen()
    {
        Provider provider;
        Connection c;
        DeviceInfo info(u"phone"_s, QSslCertificate(), u"Phone"_s, DeviceType::Phone);
        auto link = provider.link(info, c.multiplexer, c.channel);
        QTemporaryDir dir;
        QSharedPointer<QFile> picture(new QFile(dir.filePath(u"art"_s)));
        QVERIFY(picture->open(QIODevice::ReadWrite));
        picture->write("picture");
        picture->seek(0);
        QVERIFY(QFile::remove(picture->fileName()));
        NetworkPacket np(u"kdeconnect.notification"_s);
        np.setPayload(picture, 7);
        QVERIFY(link->sendPacket(np));
        c.socket->receive(Read, c.socket->channel(OpenChannel), number(4096));
        QTRY_VERIFY(c.socket->m_out.contains("picture"));
        delete link;
    }
};

QTEST_GUILESS_MAIN(BluetoothLinkTest)
#include "bluetoothlinktest.moc"
