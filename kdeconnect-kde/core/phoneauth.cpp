/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "phoneauth.h"

#include <QCryptographicHash>
#include <QRandomGenerator>

#include <memory>

#include <openssl/core_names.h>
#include <openssl/evp.h>
#include <openssl/x509.h>

using Key = std::unique_ptr<EVP_PKEY, decltype(&EVP_PKEY_free)>;

static Key readKey(const QByteArray &der)
{
    auto data = reinterpret_cast<const unsigned char *>(der.constData());
    const auto end = data + der.size();
    Key key(d2i_PUBKEY(nullptr, &data, der.size()), &EVP_PKEY_free);
    char curve[32] = "";
    if (key
        && (data != end || !EVP_PKEY_is_a(key.get(), "EC")
            || !EVP_PKEY_get_utf8_string_param(key.get(), OSSL_PKEY_PARAM_GROUP_NAME, curve, sizeof(curve), nullptr) || qstrcmp(curve, "prime256v1") != 0)) {
        key.reset();
    }
    return key;
}

PhoneAuth::PhoneAuth(const QByteArray &purpose)
    : m_purpose(purpose)
{
}

bool PhoneAuth::isKey(const QByteArray &key)
{
    return readKey(key) != nullptr;
}

QByteArray PhoneAuth::newChallenge(int validMs)
{
    m_challenge.resize(32);
    QRandomGenerator::system()->fillRange(reinterpret_cast<quint32 *>(m_challenge.data()), m_challenge.size() / sizeof(quint32));
    m_valid.setRemainingTime(validMs);
    return m_challenge;
}

QByteArray PhoneAuth::message(const QByteArray &purpose, const QByteArray &challenge, const QSslCertificate &laptop, const QSslCertificate &phone)
{
    return "remote-it-up " + purpose + " v1\n" + challenge + laptop.digest(QCryptographicHash::Sha256) + phone.digest(QCryptographicHash::Sha256);
}

bool PhoneAuth::check(const QByteArray &key, const QByteArray &signature, const QSslCertificate &laptop, const QSslCertificate &phone)
{
    const QByteArray challenge = std::exchange(m_challenge, {});
    if (challenge.isEmpty() || m_valid.hasExpired() || laptop.isNull() || phone.isNull()) {
        return false;
    }
    const Key parsed = readKey(key);
    const std::unique_ptr<EVP_MD_CTX, decltype(&EVP_MD_CTX_free)> context(EVP_MD_CTX_new(), &EVP_MD_CTX_free);
    const QByteArray signedBytes = message(m_purpose, challenge, laptop, phone);
    return parsed && context && EVP_DigestVerifyInit(context.get(), nullptr, EVP_sha256(), nullptr, parsed.get()) == 1
        && EVP_DigestVerify(context.get(),
                            reinterpret_cast<const unsigned char *>(signature.constData()),
                            signature.size(),
                            reinterpret_cast<const unsigned char *>(signedBytes.constData()),
                            signedBytes.size())
        == 1;
}
