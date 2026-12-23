/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "../plugins/power/poweraction.h"

#include <QTest>

class PowerActionTest : public QObject
{
    Q_OBJECT

private Q_SLOTS:
    void calls_data()
    {
        QTest::addColumn<QString>("action");
        QTest::addColumn<QString>("member");
        QTest::addColumn<int>("arguments");
        QTest::newRow("lock") << "lock" << "Lock" << 0;
        QTest::newRow("sleep") << "sleep" << "Suspend" << 1;
        QTest::newRow("restart") << "restart" << "Reboot" << 1;
        QTest::newRow("shutdown") << "shutdown" << "PowerOff" << 1;
    }

    void calls()
    {
        QFETCH(QString, action);
        QFETCH(QString, member);
        QFETCH(int, arguments);
        const QDBusMessage call = powerActionCall(action);
        QCOMPARE(call.type(), QDBusMessage::MethodCallMessage);
        QCOMPARE(call.member(), member);
        QCOMPARE(call.arguments().size(), arguments);
    }

    void refusesAnythingElse()
    {
        for (const char *action : {"", "unlock", "Unlock", "PowerOff", "lock ", "hibernate"}) {
            QCOMPARE(powerActionCall(QString::fromLatin1(action)).type(), QDBusMessage::InvalidMessage);
        }
    }
};

QTEST_GUILESS_MAIN(PowerActionTest)
#include "poweractiontest.moc"
