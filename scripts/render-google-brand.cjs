// Development-only SVG packaging. Normal Android builds use the checked-in PNG.
const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');
const sharp = require('sharp');
const root = path.resolve(__dirname, '..');
const base = path.join(root, 'third-party/brand-assets');
const source = fs.readFileSync(path.join(base, 'sources/google.svg'));
const expected = JSON.parse(fs.readFileSync(path.join(base, 'sources.json'))).sources.find(x => x.file === 'google.svg');
if (crypto.createHash('sha256').update(source).digest('hex') !== expected.sha256) throw Error('Unreviewed Google source');
(async () => {
  const directory = path.join(root, 'app/src/main/res/drawable-nodpi');
  fs.mkdirSync(directory, { recursive: true });
  const output = path.join(directory, 'brand_google.png');
  await sharp(source, { density: 192 }).resize(256, 256, { fit: 'contain', background: '#00000000' }).png().toFile(output);
  fs.writeFileSync(path.join(base, 'google-renderer.json'), JSON.stringify({
    versions: sharp.versions, sourceSha256: expected.sha256,
    outputSha256: crypto.createHash('sha256').update(fs.readFileSync(output)).digest('hex'),
    dimensions: [256, 256], fit: 'contain', background: 'transparent'
  }, null, 2) + '\n');
})().catch(error => { console.error(error); process.exitCode = 1; });
