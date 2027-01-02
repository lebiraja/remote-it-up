/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#pragma once

#include <QByteArray>
#include <QDeadlineTimer>
#include <QSslCertificate>

#include "kdeconnectcore_export.h"

/**
 * Who may see and control this laptop: only a phone that signs a fresh challenge with a key from
 * its Keystore, and only if that key was accepted on this laptop.
 */
class KDECONNECTCORE_EXPORT PhoneAuth
{
public:
    static constexpr int CHALLENGE_MS = 30000;

    /** @p purpose is a part of what the phone signs, so that an answer for one thing does not open another. */
    explicit PhoneAuth(const QByteArray &purpose);

    /** Replaces the last one, which is void from here on. */
    QByteArray newChallenge(int validMs = CHALLENGE_MS);

    /**
     * Whether @p signature answers the last challenge. Right or wrong, that challenge is used up.
     * @p key is the phone's public key as SubjectPublicKeyInfo. Only P-256 is accepted.
     */
    bool check(const QByteArray &key, const QByteArray &signature, const QSslCertificate &laptop, const QSslCertificate &phone);

    /** What the phone signs. The certificates tie the answer to this pair of devices. */
    static QByteArray message(const QByteArray &purpose, const QByteArray &challenge, const QSslCertificate &laptop, const QSslCertificate &phone);

    static bool isKey(const QByteArray &key);

private:
    QByteArray m_purpose;
    QByteArray m_challenge;
    QDeadlineTimer m_valid;
};
