"""Prepare the Android core from an unmodified GitHub codeload archive."""
import argparse
import hashlib
import io
import tarfile
import tempfile
from pathlib import Path, PurePosixPath

REVISION = '0756cfb071bf1031b60777cfa02efa360a015c32'
SOURCE_SHA256 = 'c4364e8f998c265d6af75362185ffb55cd2903aa2b951d86e2bee8b0d21034f8'
SUBSET_SHA256 = '54d8b2b08ea55db5eb8e99aee40c3be5f116c2948bd8be979b264989c0a94bff'
UPSTREAM = Path(__file__).resolve().parent / 'upstream'


def digest(stream):
    sha = hashlib.sha256()
    for block in iter(lambda: stream.read(1024 * 1024), b''):
        sha.update(block)
    return sha.hexdigest()


def prepare(download):
    names = (UPSTREAM / 'mgba.files').read_text(encoding='ascii').splitlines()
    if names != sorted(set(names)):
        raise SystemExit('mGBA manifest must be sorted and unique')
    wanted = {}
    for name in names:
        path = PurePosixPath(name)
        if (not path.parts or path.is_absolute() or '..' in path.parts or str(path) != name
                or '\\' in name or ':' in name):
            raise SystemExit(f'Invalid source path: {name!r}')
        wanted[f'mgba-{REVISION}/{name}'] = name

    # One pass over the compressed tar; retain only the small core subset.
    files = {}
    with download.open('rb') as stream:
        if digest(stream) != SOURCE_SHA256:
            raise SystemExit('Unexpected mGBA download SHA-256')
        stream.seek(0)
        with tarfile.open(fileobj=stream, mode='r|gz') as source:
            for item in source:
                name = wanted.get(item.name)
                if name is not None:
                    if not item.isfile() or name in files:
                        raise SystemExit(f'Invalid source member: {name}')
                    files[name] = source.extractfile(item).read()
    if len(files) != len(names):
        raise SystemExit('Missing mGBA sources: ' + ', '.join(sorted(set(names) - files.keys())))

    # Fresh USTAR headers use zero IDs and time, no host names or extended metadata.
    with tempfile.TemporaryDirectory(dir=UPSTREAM, prefix='.prepare-') as tmp:
        archive = Path(tmp) / 'mgba.tar'
        with tarfile.open(archive, 'w', format=tarfile.USTAR_FORMAT) as out:
            for name in names:
                info = tarfile.TarInfo(name)
                info.size = len(files[name])
                out.addfile(info, io.BytesIO(files[name]))
        with archive.open('rb') as stream:
            if digest(stream) != SUBSET_SHA256:
                raise SystemExit('Unexpected mGBA subset SHA-256')
        archive.replace(UPSTREAM / 'mgba.tar')
    print(SUBSET_SHA256, ' upstream/mgba.tar')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('download', type=Path,
                        help=f'archive from https://codeload.github.com/libretro/mgba/tar.gz/{REVISION}')
    prepare(parser.parse_args().download)
