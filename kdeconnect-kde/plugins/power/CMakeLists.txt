kdeconnect_add_plugin(kdeconnect_power SOURCES powerplugin.cpp)
target_link_libraries(kdeconnect_power
    kdeconnectcore
    Qt::DBus
    KF6::I18n
)
