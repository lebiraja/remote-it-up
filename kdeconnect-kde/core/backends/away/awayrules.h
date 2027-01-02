/**
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#pragma once

#include "kdeconnectcore_export.h"
#include "networkpacket.h"

/**
 * What may pass between this laptop and the phone when they are on different networks. The same list
 * as docs/away/features.md, section 1, and AwayRules.kt. What is not in it is refused.
 */
namespace AwayRules
{
KDECONNECTCORE_EXPORT bool mayArrive(const NetworkPacket &np);
KDECONNECTCORE_EXPORT bool mayLeave(const NetworkPacket &np);
}
