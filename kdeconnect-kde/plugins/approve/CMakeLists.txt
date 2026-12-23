kdeconnect_add_plugin(kdeconnect_approve SOURCES approveplugin.cpp)
target_link_libraries(kdeconnect_approve
    kdeconnectcore
    Qt::DBus
    KF6::I18n
)
