// Registers the resolve/load hooks so the portable core can be tested under plain Node.
// The core is written as extension-less TypeScript imports (what hvigor/ArkTS expects);
// Node needs explicit extensions, so the hooks add `.ts` and force the TypeScript loader.
import { register } from 'node:module';

register('./hooks.mjs', import.meta.url);
