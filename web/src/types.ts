export type BlockMode = 'OUTPUT' | 'INPUT';
export type BlockTier = 'WOOD' | 'STONE' | 'IRON' | 'DIAMOND' | 'NETHERITE' | 'ETERNAL';
export type FaceName = 'north' | 'south' | 'east' | 'west' | 'up' | 'down';

export interface TierCapabilities {
  rps: number;
  burst: number;
  analogSignal: boolean;
  pulse: boolean;
  batchFaces: boolean;
  basicSensors: boolean;
  neighborSensors: boolean;
  pistonMovable: boolean;
  localScan: boolean;
  maxScanRadius: number;
  entityRadar: boolean;
  voxelCamera: boolean;
  maxCamWidth: number;
  maxCamHeight: number;
  chunkLeaseMaxSec: number;
  repairLabel: string;
}

export const FACES: FaceName[] = ['up', 'north', 'east', 'south', 'west', 'down'];

export const FACE_META: Record<FaceName, { label: string; zh: string; axis: string }> = {
  up: { label: 'UP', zh: '顶部', axis: '+Y' },
  down: { label: 'DOWN', zh: '底部', axis: '-Y' },
  north: { label: 'NORTH', zh: '北面', axis: '-Z' },
  south: { label: 'SOUTH', zh: '南面', axis: '+Z' },
  east: { label: 'EAST', zh: '东面', axis: '+X' },
  west: { label: 'WEST', zh: '西面', axis: '-X' },
};

export interface BlockInfo {
  id: string;
  token?: string;
  mode: BlockMode;
  tier?: BlockTier;
  tierName?: string;
  durability?: number;
  maxDurability?: number;
  infiniteDurability?: boolean;
  depleted?: boolean;
  capabilities?: TierCapabilities;
  label: string;
  world: string;
  x: number;
  y: number;
  z: number;
  ownerUuid: string;
  ownerName: string;
  enabled: boolean;
  chunkLoaded: boolean;
  chunkLeaseUntil?: number;
  faces: Record<FaceName, number>;
  createdAt: number;
  lastApiCallAt: number;
  totalCalls: number;
  serverTps?: number;
  transport?: string;
}

export interface NeighborSensor {
  material: string;
  blockData: string;
  solid: boolean;
  liquid: boolean;
  light: number;
  skyLight: number;
  blockLight: number;
  power: number;
  container?: {
    occupiedSlots: number;
    totalSlots: number;
    fillRatio: number;
    comparatorSignal: number;
  };
}

export interface SensorData {
  id: string;
  world: string;
  chunkLoaded: boolean;
  chunkLeaseUntil?: number;
  coords: { x: number; y: number; z: number; chunkX: number; chunkZ: number };
  environment?: {
    environment: string;
    biome: string;
    time: number;
    isDay: boolean;
    weather: string;
    temperature: number;
  };
  light?: { level: number; sky: number; block: number };
  neighbors?: Record<FaceName, NeighborSensor>;
  radar?: {
    radius: number;
    players: number;
    mobs: number;
    others: number;
    entities: Array<{ type: string; name?: string; distance: number; dx: number; dy: number; dz: number }>;
  };
}

export interface SnapshotData {
  id: string;
  face: FaceName;
  width: number;
  height: number;
  centerMaterial: string;
  centerDistance: number;
  renderMs: number;
  pixelsHex: string;
  summary: Array<{ material: string; pixels: number }>;
}

export interface ScanData {
  id: string;
  radius: number;
  oresMasked: boolean;
  chunkLoaded: boolean;
  palette: string[];
  blocks: Array<[number, number, number, number]>;
}

export interface ServerMetrics {
  tps: number;
  totalBlocks: number;
  outputBlocks: number;
  inputBlocks: number;
  loadedBlocks: number;
  requestsLastMinute: number;
  throttledLastMinute: number;
  activeStreams: number;
  directEnabled: boolean;
  directPort: number;
  workerEnabled: boolean;
  workerConnected: boolean;
  mcVersion: string;
  pluginVersion: string;
  uptimeSeconds: number;
}

export interface AdminOverview {
  metrics: ServerMetrics;
  blocks: BlockInfo[];
  sessionExpiresAt: number;
}

export interface ApiResponse<T = unknown> {
  status: number;
  ok: boolean;
  latencyMs: number;
  headers: Record<string, string>;
  data: T;
  rawText: string;
}
