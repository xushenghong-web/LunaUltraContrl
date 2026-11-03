"""Bootstrap protobuf subset: varint/blob/fields codecs plus the bodies the
BLE exchange needs (GetOptions, capability query, key exchange, authorization).

Adapted from OpenInstaCine tools/luna_wire.py (Apache-2.0). Bodies are proto3
on the wire; default values are omitted, so an absent field is not zero.
"""

from __future__ import annotations


def varint(value: int) -> bytes:
    if not 0 <= value < 1 << 64:
        raise ValueError("Expected unsigned 64-bit varint")
    result = bytearray()
    while value > 127:
        result.append((value & 127) | 128)
        value >>= 7
    result.append(value)
    return bytes(result)


def tag(field: int, wire: int) -> bytes:
    if not 0 < field < 1 << 29:
        raise ValueError("Invalid protobuf field number")
    return varint((field << 3) | wire)


def integer(field: int, value: int) -> bytes:
    return tag(field, 0) + varint(value)


def blob(field: int, value: bytes) -> bytes:
    return tag(field, 2) + varint(len(value)) + value


def options(numbers: list[int]) -> bytes:
    """GetOptions body: repeated field 1 = requested option type numbers."""
    if not numbers or any(n <= 0 for n in numbers):
        raise ValueError("GetOptions requires option type numbers")
    return b"".join(integer(1, number) for number in numbers)


def read_varint(data: bytes, offset: int) -> tuple[int, int]:
    value = 0
    for shift in range(0, 70, 7):
        if offset >= len(data):
            raise ValueError("Truncated varint")
        byte = data[offset]
        offset += 1
        if shift == 63 and byte > 1:
            raise ValueError("Varint overflow")
        value |= (byte & 127) << shift
        if not byte & 128:
            return value, offset
    raise ValueError("Varint overflow")


def fields(data: bytes) -> list[tuple[int, int, int | bytes]]:
    offset, result = 0, []
    while offset < len(data):
        tagged, offset = read_varint(data, offset)
        field, wire = tagged >> 3, tagged & 7
        if not 0 < field < 1 << 29:
            raise ValueError("Invalid protobuf field number")
        if wire == 0:
            value, offset = read_varint(data, offset)
        elif wire in (1, 2, 5):
            if wire == 2:
                size, offset = read_varint(data, offset)
            else:
                size = 8 if wire == 1 else 4
            if offset + size > len(data):
                raise ValueError("Truncated protobuf field")
            value = data[offset:offset + size]
            offset += size
        else:
            raise ValueError("Unsupported protobuf wire type")
        result.append((field, wire, value))
    return result


def one(data: bytes, number: int, default=None):
    """Singular protobuf field: the last occurrence wins; body fully validated."""
    return next((value for field, _, value in reversed(fields(data))
                 if field == number), default)


def encryption_schemes(data: bytes) -> list[int]:
    """Parse the capability-query reply: repeated field 1, varint or packed."""
    result = []
    for field, wire, value in fields(data):
        if field != 1:
            continue
        if wire == 0:
            result.append(value)
        elif wire == 2:
            offset = 0
            while offset < len(value):
                scheme, offset = read_varint(value, offset)
                result.append(scheme)
        else:
            raise ValueError("Invalid encryption-capability field")
    return result
