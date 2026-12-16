import { fileIo as fs } from '@kit.CoreFileKit';
import { VaultStorage } from './Ports';

const NAME = /^[a-z0-9][a-z0-9.-]{0,63}$/;
const MAX_BYTES = 16 * 1024 * 1024;

/** App-private files with temp-file + fsync + rename replacement, so a crash never leaves a torn file. */
export class FileVaultStorage implements VaultStorage {
  private readonly directory: string;

  constructor(directory: string) {
    this.directory = directory;
  }

  private path(name: string): string {
    if (!NAME.test(name) || name.endsWith('.tmp')) {
      throw new Error('Invalid storage name');
    }
    return `${this.directory}/${name}`;
  }

  read(name: string): Uint8Array | null {
    const path = this.path(name);
    if (!fs.accessSync(path)) {
      return null;
    }
    const size = fs.statSync(path).size;
    if (size < 0 || size > MAX_BYTES) {
      throw new Error('Stored data has an invalid size');
    }
    const file = fs.openSync(path, fs.OpenMode.READ_ONLY);
    try {
      const buffer = new ArrayBuffer(size);
      const count = fs.readSync(file.fd, buffer);
      if (count !== size) {
        throw new Error('Stored data is truncated');
      }
      return new Uint8Array(buffer);
    } finally {
      fs.closeSync(file);
    }
  }

  writeAtomic(name: string, bytes: Uint8Array): void {
    if (bytes.length > MAX_BYTES) {
      throw new Error('Data too large');
    }
    const target = this.path(name);
    const temporary = `${target}.tmp`;
    const file = fs.openSync(temporary, fs.OpenMode.CREATE | fs.OpenMode.WRITE_ONLY | fs.OpenMode.TRUNC);
    try {
      const copy = new ArrayBuffer(bytes.length);
      new Uint8Array(copy).set(bytes);
      const written = fs.writeSync(file.fd, copy);
      if (written !== bytes.length) {
        throw new Error('Short write');
      }
      fs.fsyncSync(file.fd);
    } finally {
      fs.closeSync(file);
    }
    fs.renameSync(temporary, target);
  }

  remove(name: string): void {
    const path = this.path(name);
    if (fs.accessSync(path)) {
      fs.unlinkSync(path);
    }
    const temporary = `${path}.tmp`;
    if (fs.accessSync(temporary)) {
      fs.unlinkSync(temporary);
    }
  }
}
