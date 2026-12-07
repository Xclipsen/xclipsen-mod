#!/usr/bin/env python3
"""Merges the Galatea chunks of several Bobby world caches into one set of region files for the testmod.

The testmod imports Galatea terrain from one Bobby world folder (`-Dxclipsen.testmod.bobbyRegionDir`, default: the
cache on `lab`). Every Bobby folder of a Galatea lobby only holds the chunks that client saw, so on a machine without
that cache this script takes each chunk from the first source folder that has it (sources in priority order) and
writes plain Anvil region files. Chunk payloads are copied byte for byte; only chunks inside the box are kept.

    scripts/merge-bobby-regions.py data/galatea-region SRC_DIR [SRC_DIR ...]
    scripts/merge-bobby-regions.py --box -1041,-376,-159,244 OUT SRC...   # block box minX,maxX,minZ,maxZ

See docs/hideonleaf-planner.md.
"""
import argparse
import os
import struct
import sys

SECTOR = 4096
# Galatea proper (TestWorld.GALATEA_*) plus two chunks of margin.
DEFAULT_BOX = (-1009 - 32, -408 + 32, -127 - 32, 212 + 32)


def read_region(path):
    """Chunk index (0..1023) -> (timestamp, raw payload incl. length and compression byte)."""
    chunks = {}
    with open(path, 'rb') as handle:
        data = handle.read()
    if len(data) < 2 * SECTOR:
        return chunks
    for index in range(1024):
        location = int.from_bytes(data[4 * index:4 * index + 3], 'big')
        sectors = data[4 * index + 3]
        if location == 0 or sectors == 0:
            continue
        start = location * SECTOR
        if start + 5 > len(data):
            continue
        length = struct.unpack_from('>i', data, start)[0]
        if length <= 1 or start + 4 + length > len(data):
            continue
        compression = data[start + 4]
        if compression & 128:
            continue  # external .mcc chunk: not supported, skip
        timestamp = struct.unpack_from('>i', data, SECTOR + 4 * index)[0]
        chunks[index] = (timestamp, data[start:start + 4 + length])
    return chunks


def write_region(path, chunks):
    """Writes the chunks; returns the indices of those left out (over 255 sectors: too big for the location table)."""
    locations = bytearray(SECTOR)
    timestamps = bytearray(SECTOR)
    body = bytearray()
    sector = 2
    skipped = []
    for index in sorted(chunks):
        timestamp, payload = chunks[index]
        padded = payload + bytes((-len(payload)) % SECTOR)
        count = len(padded) // SECTOR
        if count > 255:
            skipped.append(index)
            continue
        locations[4 * index:4 * index + 3] = sector.to_bytes(3, 'big')
        locations[4 * index + 3] = count
        struct.pack_into('>i', timestamps, 4 * index, timestamp)
        body += padded
        sector += count
    temporary = path + '.tmp'
    with open(temporary, 'wb') as handle:
        handle.write(locations)
        handle.write(timestamps)
        handle.write(body)
    os.replace(temporary, path)
    return skipped


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--box', default=','.join(map(str, DEFAULT_BOX)), help='block box minX,maxX,minZ,maxZ')
    parser.add_argument('out')
    parser.add_argument('sources', nargs='+')
    args = parser.parse_args()
    min_x, max_x, min_z, max_z = (int(v) for v in args.box.split(','))
    chunk_box = (min_x >> 4, max_x >> 4, min_z >> 4, max_z >> 4)
    os.makedirs(args.out, exist_ok=True)

    merged = {}
    origin = {}
    for source in args.sources:
        for name in sorted(os.listdir(source)):
            parts = name.split('.')
            if len(parts) != 4 or parts[0] != 'r' or parts[3] != 'mca':
                continue
            region_x, region_z = int(parts[1]), int(parts[2])
            for index, chunk in read_region(os.path.join(source, name)).items():
                chunk_x = region_x * 32 + index % 32
                chunk_z = region_z * 32 + index // 32
                if not (chunk_box[0] <= chunk_x <= chunk_box[1] and chunk_box[2] <= chunk_z <= chunk_box[3]):
                    continue
                key = (region_x, region_z)
                if index in merged.setdefault(key, {}):
                    continue
                merged[key][index] = chunk
                origin[(key, index)] = source

    # Only chunks actually written count, per source and in the total.
    written = {}
    total = 0
    skipped_total = 0
    for (region_x, region_z), chunks in sorted(merged.items()):
        skipped = set(write_region(os.path.join(args.out, 'r.%d.%d.mca' % (region_x, region_z)), chunks))
        for index in sorted(chunks):
            if index in skipped:
                print('skipped chunk %d,%d from %s: %d bytes, over 255 sectors' % (
                    region_x * 32 + index % 32, region_z * 32 + index // 32, origin[((region_x, region_z), index)],
                    len(chunks[index][1])), file=sys.stderr)
                continue
            source = origin[((region_x, region_z), index)]
            written[source] = written.get(source, 0) + 1
        total += len(chunks) - len(skipped)
        skipped_total += len(skipped)
    for source in args.sources:
        print('%6d chunks from %s' % (written.get(source, 0), source))
    print('%6d chunks in %d region files -> %s' % (total, len(merged), args.out))
    if skipped_total:
        print('%6d chunks skipped (over 255 sectors)' % skipped_total)
    return 0 if total else 1


if __name__ == '__main__':
    sys.exit(main())
