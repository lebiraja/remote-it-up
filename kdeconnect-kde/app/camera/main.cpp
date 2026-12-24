/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include <QCommandLineParser>
#include <QFontDatabase>
#include <QGuiApplication>
#include <QIcon>
#include <QQmlApplicationEngine>
#include <QQuickStyle>
#include <QWindow>

#include <KDBusService>

#include "../raisewindow.h"
#include "cameracontrol.h"

using namespace Qt::StringLiterals;

int main(int argc, char *argv[])
{
    QGuiApplication app(argc, argv);
    app.setOrganizationDomain(u"kde.org"_s);
    app.setApplicationName(u"remoteitup.camera"_s);
    app.setApplicationDisplayName(u"Phone camera"_s);
    app.setDesktopFileName(u"org.kde.remoteitup.camera"_s);
    app.setWindowIcon(QIcon::fromTheme(u"kdeconnect"_s));

    QCommandLineParser parser;
    const QCommandLineOption deviceOption(u"device"_s, u"The phone's id. The first one in reach if left out."_s, u"id"_s);
    parser.addOption(deviceOption);
    parser.addHelpOption();
    parser.process(app);

    KDBusService service(KDBusService::Unique);

    QFontDatabase::addApplicationFont(u":/remoteitup/IBMPlexSans.ttf"_s);
    QGuiApplication::setFont(QFont(u"IBM Plex Sans"_s, 11));
    QQuickStyle::setStyle(u"Basic"_s);

    const QString device = parser.isSet(deviceOption) ? parser.value(deviceOption) : CameraControl::firstPhone();
    QQmlApplicationEngine engine;
    engine.setInitialProperties({{u"device"_s, device}});
    engine.loadFromModule("dev.remoteitup.camera", "CameraWindow");
    if (engine.rootObjects().isEmpty()) {
        return 1;
    }
    auto window = qobject_cast<QWindow *>(engine.rootObjects().constFirst());
    QObject::connect(&service, &KDBusService::activateRequested, window, [window] {
        raiseWindow(window);
    });
    // Turning the camera off takes a moment. Opening it again meanwhile needs a new window.
    QObject::connect(window, &QWindow::visibleChanged, &service, [&service](bool visible) {
        if (!visible) {
            service.unregister();
        }
    });
    return app.exec();
}
