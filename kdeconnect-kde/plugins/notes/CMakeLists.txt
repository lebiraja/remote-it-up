kdeconnect_add_plugin(kdeconnect_notes SOURCES notesplugin.cpp notesstore.cpp)
target_link_libraries(kdeconnect_notes
    kdeconnectcore
    KF6::CoreAddons
)
