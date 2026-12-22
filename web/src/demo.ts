import type { BlockInfo, ScanData, SensorData, SnapshotData } from './types';

export function createDemoBlock(): BlockInfo {
  return {
    id: 'out_demo9f4a',
    mode: 'OUTPUT',
    tier: 'DIAMOND',
    tierName: '钻石',
    durability: 142680,
    maxDurability: 150000,
    infiniteDurability: false,
    depleted: false,
    capabilities: {
      rps: 20,
      burst: 40,
      analogSignal: true,
      pulse: true,
      batchFaces: true,
      basicSensors: true,
      neighborSensors: true,
      pistonMovable: true,
      localScan: true,
      maxScanRadius: 2,
      entityRadar: true,
      voxelCamera: true,
      maxCamWidth: 32,
      maxCamHeight: 22,
      chunkLeaseMaxSec: 30,
      repairLabel: '钻石',
    },
    label: 'Main Base Gate Controller',
    world: 'world',
    x: 142,
    y: 68,
    z: -310,
    ownerUuid: '00000000-0000-0000-0000-000000000001',
    ownerName: 'Alex',
    enabled: true,
    chunkLoaded: true,
    faces: { up: 15, north: 12, east: 8, south: 0, west: 4, down: 0 },
    createdAt: Date.now() - 86400000,
    lastApiCallAt: Date.now() - 4000,
    totalCalls: 7320,
    serverTps: 20.0,
    transport: 'demo-preview',
  };
}

export function createDemoSensors(): SensorData {
  return {
    id: 'out_demo9f4a',
    world: 'world',
    chunkLoaded: true,
    coords: { x: 142, y: 68, z: -310, chunkX: 8, chunkZ: -20 },
    environment: {
      environment: 'NORMAL',
      biome: 'PLAINS',
      time: 6420,
      isDay: true,
      weather: 'CLEAR',
      temperature: 0.8,
    },
    light: { level: 15, sky: 15, block: 9 },
    neighbors: {
      up: { material: 'REDSTONE_WIRE', blockData: 'power=15', solid: false, liquid: false, light: 15, skyLight: 15, blockLight: 0, power: 15 },
      north: { material: 'REDSTONE_WIRE', blockData: 'power=12', solid: false, liquid: false, light: 14, skyLight: 14, blockLight: 6, power: 12 },
      east: {
        material: 'CHEST',
        blockData: 'facing=west',
        solid: true,
        liquid: false,
        light: 12,
        skyLight: 12,
        blockLight: 8,
        power: 0,
        container: { occupiedSlots: 22, totalSlots: 27, fillRatio: 0.815, comparatorSignal: 12 },
      },
      south: { material: 'AIR', blockData: 'air', solid: false, liquid: false, light: 15, skyLight: 15, blockLight: 0, power: 0 },
      west: { material: 'REDSTONE_LAMP', blockData: 'lit=true', solid: true, liquid: false, light: 15, skyLight: 10, blockLight: 15, power: 4 },
      down: { material: 'SMOOTH_STONE', blockData: 'smooth_stone', solid: true, liquid: false, light: 0, skyLight: 0, blockLight: 0, power: 0 },
    },
    radar: {
      radius: 8,
      players: 1,
      mobs: 2,
      others: 0,
      entities: [
        { type: 'PLAYER', distance: 3.4, dx: 1.2, dy: 0, dz: 3.1 },
        { type: 'IRON_GOLEM', distance: 6.2, dx: -4.1, dy: 0, dz: -4.5 },
      ],
    },
  };
}

export function createDemoSnapshot(): SnapshotData {
  const width = 32;
  const height = 22;
  let hex = '';
  for (let y = 0; y < height; y++) {
    for (let x = 0; x < width; x++) {
      let c = '66a6f5';
      if (y < 5) c = '4e8ee4';
      else if (y >= 16) c = (x + y) % 3 === 0 ? '4d8936' : '5d9c42';
      else if (x >= 8 && x <= 23 && y >= 7 && y <= 15) {
        if (x >= 14 && x <= 17 && y >= 11) c = '3f4756';
        else if ((x === 11 || x === 20) && y === 10) c = 'f59e0b';
        else if (y === 7) c = '475569';
        else c = (x + y) % 2 === 0 ? '7e8491' : '6f7582';
      } else if (x >= 2 && x <= 5 && y >= 10 && y <= 15) {
        c = y <= 12 ? '3a742c' : '8a603e';
      }
      hex += c;
    }
  }
  return {
    id: 'out_demo9f4a',
    face: 'north',
    width,
    height,
    centerMaterial: 'STONE_BRICKS',
    centerDistance: 7.5,
    renderMs: 0.84,
    pixelsHex: hex,
    summary: [
      { material: 'STONE_BRICKS', pixels: 120 },
      { material: 'GRASS_BLOCK', pixels: 96 },
    ],
  };
}

export function createDemoScan(): ScanData {
  return {
    id: 'out_demo9f4a',
    radius: 2,
    oresMasked: true,
    chunkLoaded: true,
    palette: ['REDSTONE_WIRE', 'CHEST', 'REDSTONE_LAMP', 'SMOOTH_STONE', 'GRASS_BLOCK', 'MASKED_STONE'],
    blocks: [
      [0, 1, 0, 0],
      [0, 0, -1, 0],
      [0, 0, -2, 0],
      [1, 0, 0, 1],
      [-1, 0, 0, 2],
      [0, -1, 0, 3],
      [1, -1, 0, 3],
      [-1, -1, 0, 3],
      [0, -1, -1, 4],
      [1, -1, -1, 4],
      [-1, -1, 1, 4],
      [2, -2, -1, 5],
      [-2, -2, 1, 5],
    ],
  };
}
