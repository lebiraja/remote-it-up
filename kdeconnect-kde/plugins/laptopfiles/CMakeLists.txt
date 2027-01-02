# SPDX-FileCopyrightText: 2027 Lebi
# SPDX-License-Identifier: BSD-2-Clause

kdeconnect_add_plugin(kdeconnect_laptopfiles SOURCES laptopfilesplugin.cpp safefolder.cpp)
target_link_libraries(kdeconnect_laptopfiles
    kdeconnectcore
    KF6::CoreAddons
    KF6::I18n
)
