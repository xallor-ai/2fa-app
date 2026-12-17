import { huks } from '@kit.UniversalKeystoreKit';
import { secureRandomBytes } from './SecureRandom';
import { KeyProtection } from './Ports';

const ALIAS = 'xallor.local-vault.v1';
const VERSION = 1;
const NONCE_SIZE = 12;
const TAG_SIZE = 16;
const AAD_LABEL = 'xallor:harmony:local-vault:v1';

function aadBytes(): Uint8Array {
  const out = new Uint8Array(AAD_LABEL.length);
  for (let i = 0; i < AAD_LABEL.length; i++) {
    out[i] = AAD_LABEL.charCodeAt(i);
  }
  return out;
}

function baseParams(): huks.HuksParam[] {
  return [
    { tag: huks.HuksTag.HUKS_TAG_ALGORITHM, value: huks.HuksKeyAlg.HUKS_ALG_AES },
    { tag: huks.HuksTag.HUKS_TAG_KEY_SIZE, value: huks.HuksKeySize.HUKS_AES_KEY_SIZE_256 },
    { tag: huks.HuksTag.HUKS_TAG_PADDING, value: huks.HuksKeyPadding.HUKS_PADDING_NONE },
    { tag: huks.HuksTag.HUKS_TAG_BLOCK_MODE, value: huks.HuksCipherMode.HUKS_MODE_GCM },
  ];
}

/**
 * Seals local data with a non-exportable AES-256-GCM key held by the Universal Keystore (HUKS).
 * Envelope: version(1) || nonce(12) || ciphertext || tag(16). The key is created on first use and is
 * never readable by the app. Every failure is reported as an exception; callers must fail closed.
 */
export class HuksKeyProtection implements KeyProtection {
  private async ensureKey(): Promise<void> {
    const properties = baseParams();
    properties.push({ tag: huks.HuksTag.HUKS_TAG_PURPOSE, value: huks.HuksKeyPurpose.HUKS_KEY_PURPOSE_ENCRYPT | huks.HuksKeyPurpose.HUKS_KEY_PURPOSE_DECRYPT });
    const options: huks.HuksOptions = { properties: properties };
    if (!(await huks.isKeyItemExist(ALIAS, options))) {
      await huks.generateKeyItem(ALIAS, options);
    }
  }

  private async run(purpose: huks.HuksKeyPurpose, nonce: Uint8Array, input: Uint8Array, tag: Uint8Array | null): Promise<Uint8Array> {
    const properties = baseParams();
    properties.push({ tag: huks.HuksTag.HUKS_TAG_PURPOSE, value: purpose });
    properties.push({ tag: huks.HuksTag.HUKS_TAG_NONCE, value: nonce });
    properties.push({ tag: huks.HuksTag.HUKS_TAG_ASSOCIATED_DATA, value: aadBytes() });
    const init: huks.HuksOptions = { properties: properties };
    const session = await huks.initSession(ALIAS, init);
    const finishProperties = baseParams();
    finishProperties.push({ tag: huks.HuksTag.HUKS_TAG_PURPOSE, value: purpose });
    finishProperties.push({ tag: huks.HuksTag.HUKS_TAG_NONCE, value: nonce });
    finishProperties.push({ tag: huks.HuksTag.HUKS_TAG_ASSOCIATED_DATA, value: aadBytes() });
    if (tag !== null) {
      finishProperties.push({ tag: huks.HuksTag.HUKS_TAG_AE_TAG, value: tag });
    }
    const finish: huks.HuksOptions = { properties: finishProperties, inData: input };
    const result = await huks.finishSession(session.handle, finish);
    if (result.outData === undefined) {
      throw new Error('Keystore returned no data');
    }
    return result.outData;
  }

  async seal(plaintext: Uint8Array): Promise<Uint8Array> {
    await this.ensureKey();
    const nonce = secureRandomBytes(NONCE_SIZE);
    const sealed = await this.run(huks.HuksKeyPurpose.HUKS_KEY_PURPOSE_ENCRYPT, nonce, plaintext, null);
    if (sealed.length !== plaintext.length + TAG_SIZE) {
      throw new Error('Unexpected keystore output');
    }
    const envelope = new Uint8Array(1 + NONCE_SIZE + sealed.length);
    envelope[0] = VERSION;
    envelope.set(nonce, 1);
    envelope.set(sealed, 1 + NONCE_SIZE);
    return envelope;
  }

  async open(envelope: Uint8Array): Promise<Uint8Array> {
    if (envelope.length < 1 + NONCE_SIZE + TAG_SIZE || envelope[0] !== VERSION) {
      throw new Error('Invalid sealed data');
    }
    const nonce = envelope.slice(1, 1 + NONCE_SIZE);
    const body = envelope.slice(1 + NONCE_SIZE, envelope.length - TAG_SIZE);
    const tag = envelope.slice(envelope.length - TAG_SIZE);
    return await this.run(huks.HuksKeyPurpose.HUKS_KEY_PURPOSE_DECRYPT, nonce, body, tag);
  }

  async destroy(): Promise<void> {
    const options: huks.HuksOptions = { properties: baseParams() };
    if (await huks.isKeyItemExist(ALIAS, options)) {
      await huks.deleteKeyItem(ALIAS, options);
    }
  }
}
