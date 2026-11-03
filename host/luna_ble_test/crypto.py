"""Scheme-3 session crypto: P-256 ECDH, HKDF-SHA256 key derivation, and the
key-exchange reply validation.

Adapted from OpenInstaCine tools/luna_wire.py (Apache-2.0). Keys are
per-connection ephemeral; never persisted.
"""

from __future__ import annotations

from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.kdf.hkdf import HKDF
from cryptography.hazmat.primitives.serialization import Encoding, PublicFormat

HKDF_SALT = b"UCD2-ENCRYPT"
HKDF_INFO = b"AES-SESSION-KEY"
SCHEME_P256_AESGCM = 3

# EncryptErrorCode: unknown 0, none 1, unsupported scheme 2, bad public key 3,
# derivation failure 4, no common scheme 5. Success is 1, not 0.
ENCRYPT_ERROR_NONE = 1


def generate_keypair():
    """Fresh ephemeral P-256 keypair; returns (private_key, 65-byte public point)."""
    private = ec.generate_private_key(ec.SECP256R1())
    public = private.public_key().public_bytes(Encoding.X962, PublicFormat.UncompressedPoint)
    return private, public


def derive_key(shared_secret: bytes) -> bytes:
    return HKDF(algorithm=hashes.SHA256(), length=16, salt=HKDF_SALT,
                info=HKDF_INFO).derive(shared_secret)


def complete_key_exchange(private_key, reply: bytes) -> bytes:
    """Validate the camera reply and derive the AES-128-GCM session key.

    Reply body: field 1 = error code (success is ENCRYPT_ERROR_NONE = 1),
    field 2 = camera 65-byte uncompressed P-256 public point.
    """
    from .proto import one

    if one(reply, 1, 0) != ENCRYPT_ERROR_NONE:
        raise ValueError("Camera key exchange did not report ENCRYPT_ERROR_NONE (1)")
    peer = one(reply, 2)
    if not isinstance(peer, bytes) or len(peer) != 65 or peer[0] != 4:
        raise ValueError("Invalid camera P-256 public key encoding")
    public_key = ec.EllipticCurvePublicKey.from_encoded_point(ec.SECP256R1(), peer)
    return derive_key(private_key.exchange(ec.ECDH(), public_key))
