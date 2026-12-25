import type { BlockMode, BlockTier } from '../types';

/**
 * Procedural 16x16 face textures. They follow the base material each tier really uses in game
 * (see BlockTier.java), so the block on screen is recognizably the block in the world.
 */
type Rgb = [number, number, number];
type Shader = (x: number, y: number, noise: number) => Rgb;

const N = 16;
const hex = (h: string): Rgb => [0, 2, 4].map((i) => parseInt(h.slice(i, i + 2), 16)) as Rgb;
const mul = ([r, g, b]: Rgb, k: number): Rgb => [r * k, g * k, b * k];
const edge = (x: number, y: number) => Math.min(x, y, N - 1 - x, N - 1 - y);

function grain(base: string): Shader {
  const c = hex(base);
  return (x, y, n) => mul(c, (x % 5 === 0 ? 0.84 : 1) * (0.94 + n * 0.12) * (((x * 7 + (y >> 2)) % 6) === 0 ? 0.92 : 1));
}
function polished(base: string): Shader {
  const c = hex(base);
  return (x, y, n) => mul(c, (edge(x, y) === 0 ? (x === 0 || y === 0 ? 1.12 : 0.8) : 1) * (0.93 + n * 0.14));
}
function rings(base: string): Shader {
  const c = hex(base);
  return (x, y, n) => mul(c, ([0.78, 1.1, 0.96, 0.74, 1.08, 1, 0.8, 1][edge(x, y)] ?? 1) * (0.95 + n * 0.1));
}
function ingots(base: string): Shader {
  const c = hex(base);
  return (x, y, n) => mul(c, (edge(x, y) === 0 ? 0.82 : [1.04, 1, 0.97, 0.9][y % 4]) * (0.985 + n * 0.03));
}
function gem(base: string): Shader {
  const c = hex(base);
  return (x, y, n) => {
    const e = edge(x, y);
    const shade = e === 0 ? 0.72 : e === 1 ? (x + y < N ? 1.3 : 0.86) : (x + y) % 7 === 0 ? 1.22 : 1;
    return mul(c, shade * (0.97 + n * 0.06));
  };
}
function tiles(base: string): Shader {
  const c = hex(base);
  return (x, y, n) => mul(c, (x % 8 === 0 || y % 8 === 0 ? 0.62 : x % 8 === 1 || y % 8 === 1 ? 1.2 : 1) * (0.9 + n * 0.2));
}
function speckled(base: string, fleck: string, density: number): Shader {
  const c = hex(base);
  const f = hex(fleck);
  return (_x, _y, n) => (n > 1 - density ? f : mul(c, 0.8 + n * 0.45));
}
function mosaic(base: string): Shader {
  const c = hex(base);
  return (x, y, n) => mul(c, (edge(x, y) === 0 ? 0.78 : ((x >> 1) + (y >> 1)) % 2 ? 1.06 : 0.92) * (0.96 + n * 0.08));
}

const SHADERS: Record<BlockTier, Record<BlockMode, Shader>> = {
  WOOD: { OUTPUT: grain('5d4326'), INPUT: grain('785a35') },
  STONE: { OUTPUT: polished('858987'), INPUT: rings('78787a') },
  IRON: { OUTPUT: ingots('dcdcdc'), INPUT: rings('37333c') },
  DIAMOND: { OUTPUT: gem('62dbd3'), INPUT: tiles('35604f') },
  NETHERITE: { OUTPUT: rings('60453d'), INPUT: gem('443f44') },
  ETERNAL: { OUTPUT: speckled('38313a', 'e6ab35', 0.1), INPUT: mosaic('b3cdc5') },
};

const cache = new Map<string, string>();

export function blockTexture(tier: BlockTier, mode: BlockMode): string {
  const key = `${tier}/${mode}`;
  const hit = cache.get(key);
  if (hit) return hit;

  const canvas = document.createElement('canvas');
  canvas.width = canvas.height = N;
  const ctx = canvas.getContext('2d')!;
  const image = ctx.createImageData(N, N);
  let seed = 7 + key.length * 131;
  for (let i = 0; i < N * N; i++) {
    seed = (seed * 1103515245 + 12345) & 0x7fffffff;
    const [r, g, b] = SHADERS[tier][mode](i % N, Math.floor(i / N), (seed >> 8) % 1000 / 1000);
    image.data.set([r, g, b, 255], i * 4);
  }
  ctx.putImageData(image, 0, 0);
  const url = canvas.toDataURL();
  cache.set(key, url);
  return url;
}
