import * as THREE from "three";
import { OrbitControls } from "three/addons/controls/OrbitControls.js";
import { RoomEnvironment } from "three/addons/environments/RoomEnvironment.js";
import { DRACOLoader } from "three/addons/loaders/DRACOLoader.js";
import { GLTFLoader, type GLTF } from "three/addons/loaders/GLTFLoader.js";

export type BackdropTheme = "obsidian" | "slate" | "alabaster";
export type ShadingMode = "pbr" | "clay" | "wireframe" | "normals";
export type CameraPreset = "hero" | "portrait" | "front" | "side" | "top";
export type ExpressionPreset =
  | "neutral"
  | "happy"
  | "excited"
  | "sad"
  | "surprised"
  | "angry"
  | "confused"
  | "shy";
export type ConversationMood =
  | "normal"
  | "calm"
  | "happy"
  | "romantic"
  | "sad"
  | "excited"
  | "surprised"
  | "angry";

export interface AnimationClipInfo {
  index: number;
  name: string;
  duration: number;
}

export interface MeshNodeInfo {
  uuid: string;
  name: string;
  vertices: number;
  triangles: number;
  visible: boolean;
}

export interface FacialCapabilities {
  hasMorphTargets: boolean;
  morphTargetCount: number;
  hasFacialBones: boolean;
  boneControlsCount: number;
  missingControls: string[];
  activeMode: "blendshapes+bones" | "blendshapes" | "bones-only" | "none";
}

export interface MorphStats {
  mouth: number;
  blink: number;
  expression: number;
  targetNames: string[];
  facialCapabilities: FacialCapabilities;
}

export interface ModelStats {
  isProceduralDefault: boolean;
  fileName: string;
  meshCount: number;
  vertexCount: number;
  triangleCount: number;
  materialCount: number;
  dimensions: { x: number; y: number; z: number };
  animations: AnimationClipInfo[];
  meshes: MeshNodeInfo[];
  morphStats: MorphStats;
  generator?: string;
}

interface MorphBinding {
  influences: number[];
  index: number;
  weight: number;
}

interface ExpressionMorphMap {
  happy: MorphBinding[];
  excited: MorphBinding[];
  sad: MorphBinding[];
  surprised: MorphBinding[];
  angry: MorphBinding[];
  confused: MorphBinding[];
  shy: MorphBinding[];
}

interface BoneOffsetState {
  bone: THREE.Bone;
  lastQuat: THREE.Quaternion;
  hasQuat: boolean;
  lastPosOffset: THREE.Vector3;
  hasPos: boolean;
  sideSign: number; // +1 left, -1 right, 0 center
}

export interface StageEngineCallbacks {
  onStatsChange?: (stats: ModelStats) => void;
  onAnimationTick?: (time: number, duration: number) => void;
  onContextLost?: (lost: boolean) => void;
}

const BACKDROP_CONFIG: Record<
  BackdropTheme,
  { bg: number; fogDensity: number; gridPrimary: number; gridSecondary: number }
> = {
  obsidian: {
    bg: 0x0f1115,
    fogDensity: 0.045,
    gridPrimary: 0x2b3240,
    gridSecondary: 0x1a1f28,
  },
  slate: {
    bg: 0x1b212c,
    fogDensity: 0.04,
    gridPrimary: 0x3b4659,
    gridSecondary: 0x262e3d,
  },
  alabaster: {
    bg: 0xe6e8ec,
    fogDensity: 0.035,
    gridPrimary: 0xbac1cc,
    gridSecondary: 0xd5d9e0,
  },
};

const _vec3A = new THREE.Vector3();
const _vec3B = new THREE.Vector3();
const _vec3C = new THREE.Vector3();
const _faceForward = new THREE.Vector3(0, 0, 1);
const _faceRight = new THREE.Vector3(1, 0, 0);
const _faceUp = new THREE.Vector3(0, 1, 0);
const _headWorld = new THREE.Vector3();
const _eyeLWorld = new THREE.Vector3();
const _eyeRWorld = new THREE.Vector3();
const _faceAnchor = new THREE.Vector3();
const _worldUp = new THREE.Vector3(0, 1, 0);
const _tmpQuatA = new THREE.Quaternion();
const _tmpQuatB = new THREE.Quaternion();
const _tmpQuatC = new THREE.Quaternion();
const _tmpMat4 = new THREE.Matrix4();
const _box = new THREE.Box3();
const _size = new THREE.Vector3();
const _center = new THREE.Vector3();

function detectSoftwareWebGL(): boolean {
  try {
    const canvas = document.createElement("canvas");
    const gl = canvas.getContext("webgl2");
    if (!gl) return true;
    const ext = gl.getExtension("WEBGL_debug_renderer_info");
    const param = ext ? ext.UNMASKED_RENDERER_WEBGL : gl.RENDERER;
    const gpu = String(gl.getParameter(param) || "");
    gl.getExtension("WEBGL_lose_context")?.loseContext();
    return /SwiftShader|llvmpipe|softpipe|Software|Basic Render/i.test(gpu);
  } catch {
    return false;
  }
}

const MOOD_ATMOSPHERE: Record<
  ConversationMood,
  {
    bg: number;
    fogDensity: number;
    hemiSky: number;
    hemiGround: number;
    hemiIntensity: number;
    keyColor: number;
    keyIntensity: number;
    rimColor: number;
    rimIntensity: number;
    particleColor: number;
    particleOpacity: number;
    particleVelY: number;
    particleScale: number;
  }
> = {
  normal: {
    bg: 0x0f1219,
    fogDensity: 0.045,
    hemiSky: 0xdbeafe,
    hemiGround: 0x1e293b,
    hemiIntensity: 0.85,
    keyColor: 0xfff5e8,
    keyIntensity: 2.2,
    rimColor: 0x93c5fd,
    rimIntensity: 1.15,
    particleColor: 0xcbd5e1,
    particleOpacity: 0.16,
    particleVelY: 0.05,
    particleScale: 0.055,
  },
  calm: {
    bg: 0x0b1528,
    fogDensity: 0.05,
    hemiSky: 0x93c5fd,
    hemiGround: 0x172554,
    hemiIntensity: 0.9,
    keyColor: 0xe6f0ff,
    keyIntensity: 1.98,
    rimColor: 0x60a5fa,
    rimIntensity: 1.32,
    particleColor: 0x93c5fd,
    particleOpacity: 0.3,
    particleVelY: 0.04,
    particleScale: 0.06,
  },
  happy: {
    bg: 0x1f1609,
    fogDensity: 0.042,
    hemiSky: 0xfde68a,
    hemiGround: 0x451a03,
    hemiIntensity: 0.96,
    keyColor: 0xffe8b6,
    keyIntensity: 2.35,
    rimColor: 0xfbbf24,
    rimIntensity: 1.48,
    particleColor: 0xfde047,
    particleOpacity: 0.52,
    particleVelY: 0.2,
    particleScale: 0.072,
  },
  romantic: {
    bg: 0x1a0e26,
    fogDensity: 0.048,
    hemiSky: 0xf9a8d4,
    hemiGround: 0x3b0764,
    hemiIntensity: 0.95,
    keyColor: 0xffdff0,
    keyIntensity: 2.18,
    rimColor: 0xe879f9,
    rimIntensity: 1.48,
    particleColor: 0xf472b6,
    particleOpacity: 0.52,
    particleVelY: 0.14,
    particleScale: 0.075,
  },
  sad: {
    bg: 0x091322,
    fogDensity: 0.058,
    hemiSky: 0x60a5fa,
    hemiGround: 0x0f172a,
    hemiIntensity: 0.78,
    keyColor: 0xc7dcf7,
    keyIntensity: 1.72,
    rimColor: 0x38bdf8,
    rimIntensity: 1.25,
    particleColor: 0x93c5fd,
    particleOpacity: 0.45,
    particleVelY: -0.78,
    particleScale: 0.052,
  },
  excited: {
    bg: 0x1d102a,
    fogDensity: 0.042,
    hemiSky: 0xfda4af,
    hemiGround: 0x311042,
    hemiIntensity: 1.0,
    keyColor: 0xfff0d4,
    keyIntensity: 2.38,
    rimColor: 0xfb7185,
    rimIntensity: 1.56,
    particleColor: 0xfef08a,
    particleOpacity: 0.58,
    particleVelY: 0.3,
    particleScale: 0.075,
  },
  surprised: {
    bg: 0x0e182a,
    fogDensity: 0.046,
    hemiSky: 0x7dd3fc,
    hemiGround: 0x1e293b,
    hemiIntensity: 0.94,
    keyColor: 0xf0f9ff,
    keyIntensity: 2.28,
    rimColor: 0x38bdf8,
    rimIntensity: 1.45,
    particleColor: 0xbae6fd,
    particleOpacity: 0.38,
    particleVelY: 0.1,
    particleScale: 0.064,
  },
  angry: {
    bg: 0x1a0b10,
    fogDensity: 0.054,
    hemiSky: 0xfca5a5,
    hemiGround: 0x2d0a12,
    hemiIntensity: 0.82,
    keyColor: 0xffd4d4,
    keyIntensity: 1.95,
    rimColor: 0xef4444,
    rimIntensity: 1.42,
    particleColor: 0xf87171,
    particleOpacity: 0.34,
    particleVelY: 0.12,
    particleScale: 0.058,
  },
};

function createParticleGlowTexture(): THREE.CanvasTexture {
  const size = 64;
  const canvas = document.createElement("canvas");
  canvas.width = size;
  canvas.height = size;
  const ctx = canvas.getContext("2d");
  if (ctx) {
    const grad = ctx.createRadialGradient(size / 2, size / 2, 1, size / 2, size / 2, size / 2);
    grad.addColorStop(0, "rgba(255,255,255,1)");
    grad.addColorStop(0.35, "rgba(255,255,255,0.65)");
    grad.addColorStop(1, "rgba(255,255,255,0)");
    ctx.fillStyle = grad;
    ctx.fillRect(0, 0, size, size);
  }
  const tex = new THREE.CanvasTexture(canvas);
  tex.colorSpace = THREE.SRGBColorSpace;
  tex.needsUpdate = true;
  return tex;
}

const _tmpColor = new THREE.Color();

function createContactShadowTexture(): THREE.CanvasTexture {
  const size = 256;
  const canvas = document.createElement("canvas");
  canvas.width = size;
  canvas.height = size;
  const ctx = canvas.getContext("2d");
  if (ctx) {
    const gradient = ctx.createRadialGradient(
      size / 2,
      size / 2,
      size * 0.04,
      size / 2,
      size / 2,
      size * 0.48
    );
    gradient.addColorStop(0, "rgba(0, 0, 0, 0.72)");
    gradient.addColorStop(0.55, "rgba(0, 0, 0, 0.25)");
    gradient.addColorStop(1, "rgba(0, 0, 0, 0)");
    ctx.fillStyle = gradient;
    ctx.fillRect(0, 0, size, size);
  }
  const tex = new THREE.CanvasTexture(canvas);
  tex.colorSpace = THREE.SRGBColorSpace;
  tex.needsUpdate = true;
  return tex;
}

function disposeMaterial(mat: THREE.Material): void {
  const record = mat as unknown as Record<string, unknown>;
  const textureKeys = [
    "map",
    "normalMap",
    "roughnessMap",
    "metalnessMap",
    "emissiveMap",
    "aoMap",
    "alphaMap",
    "bumpMap",
    "displacementMap",
    "envMap",
    "lightMap",
  ];
  for (const key of textureKeys) {
    const maybeTex = record[key];
    if (maybeTex && typeof (maybeTex as THREE.Texture).dispose === "function") {
      (maybeTex as THREE.Texture).dispose();
    }
  }
  mat.dispose();
}

function disposeObjectTree(root: THREE.Object3D): void {
  root.traverse((node) => {
    if ((node as THREE.Mesh).isMesh) {
      const mesh = node as THREE.Mesh;
      mesh.geometry?.dispose();
      if (Array.isArray(mesh.material)) {
        mesh.material.forEach(disposeMaterial);
      } else if (mesh.material) {
        disposeMaterial(mesh.material);
      }
    }
  });
}

export class GlbStageEngine {
  private container: HTMLElement;
  private callbacks: StageEngineCallbacks;
  private isSoftwareGl: boolean;
  private renderer: THREE.WebGLRenderer;
  private scene: THREE.Scene;
  private camera: THREE.PerspectiveCamera;
  private controls: OrbitControls;
  private keyLight: THREE.DirectionalLight;
  private hemiLight: THREE.HemisphereLight;
  private rimLight: THREE.DirectionalLight;
  private envTexture: THREE.Texture;
  private gridHelper: THREE.GridHelper | null = null;
  private contactPlane: THREE.Mesh;
  private contactTexture: THREE.CanvasTexture;

  private subjectGroup: THREE.Group;
  private currentModel: THREE.Object3D | null = null;
  private isProceduralDefault = true;
  private proceduralOuterRing: THREE.Object3D | null = null;
  private proceduralInnerRing: THREE.Object3D | null = null;
  private proceduralCore: THREE.Object3D | null = null;

  private skeletonHelper: THREE.SkeletonHelper | null = null;
  private boxHelper: THREE.BoxHelper | null = null;

  private mixer: THREE.AnimationMixer | null = null;
  private clips: THREE.AnimationClip[] = [];
  private activeAction: THREE.AnimationAction | null = null;
  private activeClipIndex = 0;
  private isAnimPlaying = true;
  private animSpeed = 1;

  // Lip-sync, blinking & facial expression rig
  private mouthOpenBindings: MorphBinding[] = [];
  private mouthRoundBindings: MorphBinding[] = [];
  private blinkBindings: MorphBinding[] = [];
  private expressionBindings: ExpressionMorphMap = {
    happy: [],
    excited: [],
    sad: [],
    surprised: [],
    angry: [],
    confused: [],
    shy: [],
  };
  private allMorphNames: string[] = [];
  private jawBoneState: BoneOffsetState | null = null;
  private headBoneState: BoneOffsetState | null = null;
  private neckBoneState: BoneOffsetState | null = null;
  private eyeLeftBone: THREE.Bone | null = null;
  private eyeRightBone: THREE.Bone | null = null;
  private eyeLeftState: BoneOffsetState | null = null;
  private eyeRightState: BoneOffsetState | null = null;
  private eyelidTopBones: BoneOffsetState[] = [];
  private eyelidBotBones: BoneOffsetState[] = [];
  private eyebrowBones: BoneOffsetState[] = [];
  private lipTopBones: BoneOffsetState[] = [];
  private lipBotBones: BoneOffsetState[] = [];
  private lipSmileBones: BoneOffsetState[] = [];
  private cheekBones: BoneOffsetState[] = [];
  private eyeDist = 0.09;
  private autoFocusEnabled = false;
  private chatStageMode = false;
  private chatZoomBlend = 0;
  private activeMood: ConversationMood = "normal";
  private envDomeMeshes: Array<{ mesh: THREE.Mesh; userVisible: boolean }> = [];
  private particlePoints: THREE.Points | null = null;
  private particleMaterial: THREE.PointsMaterial | null = null;
  private particleTexture: THREE.CanvasTexture | null = null;
  private particlePhases: Float32Array = new Float32Array(0);
  private proceduralCoreMat: THREE.MeshStandardMaterial | null = null;

  private activeExpression: ExpressionPreset = "neutral";
  private expressionWeights: Record<Exclude<ExpressionPreset, "neutral">, number> = {
    happy: 0,
    excited: 0,
    sad: 0,
    surprised: 0,
    angry: 0,
    confused: 0,
    shy: 0,
  };
  private isSpeaking = false;
  private targetLipLevel = 0;
  private smoothedLipLevel = 0;
  private lipPhase = 0;
  private nextBlinkAt = 2.8;
  private blinkProgress = -1;

  private originalMaterials = new WeakMap<THREE.Mesh, THREE.Material | THREE.Material[]>();
  private clayMaterial: THREE.MeshStandardMaterial;
  private wireframeMaterial: THREE.MeshStandardMaterial;
  private normalsMaterial: THREE.MeshNormalMaterial;
  private shadingMode: ShadingMode = "pbr";

  private showGrid = true;
  private showSkeleton = false;
  private showBounds = false;
  private autoRotate = false;
  private backdrop: BackdropTheme = "obsidian";
  private modelHeight = 2.0;

  private cameraTransition: {
    active: boolean;
    targetPos: THREE.Vector3;
    targetLook: THREE.Vector3;
  } = {
    active: false,
    targetPos: new THREE.Vector3(),
    targetLook: new THREE.Vector3(),
  };

  private clock = new THREE.Clock();
  private frameId = 0;
  private renderBusy = false;
  private renderDirty = false;
  private disposed = false;
  private lastAnimEmit = 0;

  private gltfLoader: GLTFLoader;
  private dracoLoader: DRACOLoader;
  private resizeObserver: ResizeObserver;

  constructor(container: HTMLElement, callbacks: StageEngineCallbacks = {}) {
    this.container = container;
    this.callbacks = callbacks;
    this.isSoftwareGl = detectSoftwareWebGL();

    const width = Math.max(container.clientWidth, 96);
    const height = Math.max(container.clientHeight, 96);

    this.renderer = new THREE.WebGLRenderer({
      antialias: !this.isSoftwareGl,
      powerPreference: "high-performance",
      alpha: false,
    });
    this.renderer.outputColorSpace = THREE.SRGBColorSpace;
    this.renderer.toneMapping = THREE.ACESFilmicToneMapping;
    this.renderer.toneMappingExposure = 1.1;
    this.renderer.setPixelRatio(
      this.isSoftwareGl ? 1 : Math.min(window.devicePixelRatio || 1, 2)
    );
    this.renderer.setSize(width, height);
    this.renderer.shadowMap.enabled = !this.isSoftwareGl;
    this.renderer.shadowMap.type = THREE.PCFSoftShadowMap;
    this.renderer.domElement.style.display = "block";
    this.renderer.domElement.style.width = "100%";
    this.renderer.domElement.style.height = "100%";
    container.appendChild(this.renderer.domElement);

    this.scene = new THREE.Scene();
    const initialBackdrop = BACKDROP_CONFIG[this.backdrop];
    this.scene.background = new THREE.Color(initialBackdrop.bg);
    this.scene.fog = new THREE.FogExp2(initialBackdrop.bg, initialBackdrop.fogDensity);

    const pmremGenerator = new THREE.PMREMGenerator(this.renderer);
    this.envTexture = pmremGenerator.fromScene(new RoomEnvironment(), 0.04).texture;
    this.scene.environment = this.envTexture;
    pmremGenerator.dispose();

    this.camera = new THREE.PerspectiveCamera(40, width / height, 0.05, 100);
    this.camera.position.set(2.4, 1.65, 3.2);

    this.controls = new OrbitControls(this.camera, this.renderer.domElement);
    this.controls.enableDamping = !this.isSoftwareGl;
    this.controls.dampingFactor = 0.06;
    this.controls.minDistance = 0.15;
    this.controls.maxDistance = 18;
    this.controls.maxPolarAngle = Math.PI * 0.52;
    this.controls.target.set(0, 0.95, 0);
    this.controls.update();

    this.controls.addEventListener("start", () => {
      this.cameraTransition.active = false;
      if (!this.chatStageMode) {
        this.autoFocusEnabled = false;
      }
    });
    this.controls.addEventListener("change", () => {
      if (!this.needsContinuousLoop()) {
        this.requestRender();
      }
    });

    // 3-Point Studio Lighting Rig
    this.hemiLight = new THREE.HemisphereLight(0xdbeafe, 0x1e293b, 0.85);
    this.scene.add(this.hemiLight);

    this.keyLight = new THREE.DirectionalLight(0xfff5e8, 2.2);
    this.keyLight.position.set(3.5, 5.5, 3.8);
    this.keyLight.castShadow = true;
    this.keyLight.shadow.mapSize.set(2048, 2048);
    this.keyLight.shadow.camera.near = 0.5;
    this.keyLight.shadow.camera.far = 16;
    this.keyLight.shadow.camera.left = -3.2;
    this.keyLight.shadow.camera.right = 3.2;
    this.keyLight.shadow.camera.top = 3.2;
    this.keyLight.shadow.camera.bottom = -3.2;
    this.keyLight.shadow.bias = -0.0005;
    this.keyLight.shadow.normalBias = 0.02;
    this.scene.add(this.keyLight);

    this.rimLight = new THREE.DirectionalLight(0x93c5fd, 1.15);
    this.rimLight.position.set(-3.2, 3.0, -3.5);
    this.scene.add(this.rimLight);

    // Contact shadow plane grounded at y = 0
    this.contactTexture = createContactShadowTexture();
    const contactMat = new THREE.MeshBasicMaterial({
      map: this.contactTexture,
      transparent: true,
      depthWrite: false,
      opacity: 0.48,
    });
    this.contactPlane = new THREE.Mesh(new THREE.PlaneGeometry(3.4, 3.4), contactMat);
    this.contactPlane.rotation.x = -Math.PI / 2;
    this.contactPlane.position.y = 0.001;
    this.scene.add(this.contactPlane);

    this.rebuildGrid();

    this.subjectGroup = new THREE.Group();
    this.scene.add(this.subjectGroup);
    this.initMoodParticles();

    // Shared inspect materials
    this.clayMaterial = new THREE.MeshStandardMaterial({
      color: 0xd1d5db,
      roughness: 0.72,
      metalness: 0.05,
    });
    this.wireframeMaterial = new THREE.MeshStandardMaterial({
      color: 0x60a5fa,
      roughness: 0.4,
      metalness: 0.2,
      wireframe: true,
    });
    this.normalsMaterial = new THREE.MeshNormalMaterial();

    // Loaders
    this.dracoLoader = new DRACOLoader();
    this.dracoLoader.setDecoderPath("https://www.gstatic.com/draco/versioned/decoders/1.5.7/");
    this.gltfLoader = new GLTFLoader();
    this.gltfLoader.setDRACOLoader(this.dracoLoader);

    // WebGL context listeners
    this.renderer.domElement.addEventListener("webglcontextlost", this.handleContextLost);
    this.renderer.domElement.addEventListener("webglcontextrestored", this.handleContextRestored);

    this.resizeObserver = new ResizeObserver(() => this.handleResize());
    this.resizeObserver.observe(container);

    // Load default composite procedural sculpture
    this.loadProceduralDefault();
    if (!this.isSoftwareGl) {
      this.renderer.compile(this.scene, this.camera);
    }
    this.kickLoopOrRender();
  }

  private handleContextLost = (e: Event) => {
    e.preventDefault();
    this.stopLoop();
    this.callbacks.onContextLost?.(true);
  };

  private handleContextRestored = () => {
    this.callbacks.onContextLost?.(false);
    this.kickLoopOrRender();
  };

  private handleResize(): void {
    if (this.disposed) return;
    const width = Math.max(this.container.clientWidth, 96);
    const height = Math.max(this.container.clientHeight, 96);
    this.camera.aspect = width / height;
    this.camera.updateProjectionMatrix();
    this.renderer.setSize(width, height);
    if (this.autoFocusEnabled || this.chatStageMode) {
      this.focusFaceNow(true);
    } else if (!this.needsContinuousLoop()) {
      this.requestRender();
    }
  }

  private rebuildGrid(): void {
    if (this.gridHelper) {
      this.scene.remove(this.gridHelper);
      this.gridHelper.geometry.dispose();
      const mat = this.gridHelper.material;
      if (Array.isArray(mat)) mat.forEach((m) => m.dispose());
      else mat.dispose();
      this.gridHelper = null;
    }
    const cfg = BACKDROP_CONFIG[this.backdrop];
    const grid = new THREE.GridHelper(12, 24, cfg.gridPrimary, cfg.gridSecondary);
    grid.position.y = 0.002;
    const gridMat = grid.material as THREE.Material;
    gridMat.transparent = true;
    gridMat.opacity = this.backdrop === "alabaster" ? 0.55 : 0.45;
    gridMat.polygonOffset = true;
    gridMat.polygonOffsetFactor = -1;
    gridMat.polygonOffsetUnits = -1;
    grid.visible = this.showGrid;
    this.scene.add(grid);
    this.gridHelper = grid;
  }

  private clearCurrentSubject(): void {
    if (this.mixer) {
      this.mixer.stopAllAction();
      this.mixer = null;
    }
    this.activeAction = null;
    this.clips = [];
    this.proceduralOuterRing = null;
    this.proceduralInnerRing = null;
    this.proceduralCore = null;
    this.proceduralCoreMat = null;
    this.mouthOpenBindings = [];
    this.mouthRoundBindings = [];
    this.blinkBindings = [];
    this.expressionBindings = {
      happy: [],
      excited: [],
      sad: [],
      surprised: [],
      angry: [],
      confused: [],
      shy: [],
    };
    this.allMorphNames = [];
    this.jawBoneState = null;
    this.headBoneState = null;
    this.neckBoneState = null;
    this.eyeLeftBone = null;
    this.eyeRightBone = null;
    this.eyeLeftState = null;
    this.eyeRightState = null;
    this.eyelidTopBones = [];
    this.eyelidBotBones = [];
    this.eyebrowBones = [];
    this.lipTopBones = [];
    this.lipBotBones = [];
    this.lipSmileBones = [];
    this.cheekBones = [];
    this.envDomeMeshes = [];
    this.eyeDist = 0.09;

    if (this.skeletonHelper) {
      this.scene.remove(this.skeletonHelper);
      this.skeletonHelper.dispose();
      this.skeletonHelper = null;
    }
    if (this.boxHelper) {
      this.scene.remove(this.boxHelper);
      this.boxHelper.dispose();
      this.boxHelper = null;
    }
    if (this.currentModel) {
      this.subjectGroup.remove(this.currentModel);
      disposeObjectTree(this.currentModel);
      this.currentModel = null;
    }
  }

  public loadProceduralDefault(): void {
    this.clearCurrentSubject();
    this.isProceduralDefault = true;

    const root = new THREE.Group();
    root.name = "002 Studio Core";

    // Materials with calibrated PBR variation (>= 0.25 roughness spread)
    const darkTitanium = new THREE.MeshStandardMaterial({
      color: 0x1e2430,
      metalness: 0.85,
      roughness: 0.35,
    });
    const brushedBrass = new THREE.MeshPhysicalMaterial({
      color: 0xd4a853,
      metalness: 0.94,
      roughness: 0.18,
      anisotropy: 0.7,
    });
    const matteCeramic = new THREE.MeshStandardMaterial({
      color: 0xe2e8f0,
      metalness: 0.08,
      roughness: 0.78,
    });
    const opticalCore = new THREE.MeshPhysicalMaterial({
      color: 0x60a5fa,
      metalness: 0.05,
      roughness: 0.08,
      transmission: this.isSoftwareGl ? 0 : 0.88,
      transparent: true,
      opacity: this.isSoftwareGl ? 0.42 : 1,
      ior: 1.56,
      thickness: 0.8,
      clearcoat: 1.0,
    });
    const accentGlow = new THREE.MeshStandardMaterial({
      color: 0x3b82f6,
      emissive: 0x2563eb,
      emissiveIntensity: 0.9,
      metalness: 0.2,
      roughness: 0.25,
    });

    // 1. Pedestal Base (grounded at y = 0)
    const base = new THREE.Mesh(new THREE.CylinderGeometry(0.68, 0.76, 0.1, 48), darkTitanium);
    base.name = "Pedestal Base";
    base.position.y = 0.05;
    base.castShadow = true;
    base.receiveShadow = true;
    root.add(base);

    // 2. Ceramic Accent Collar
    const collar = new THREE.Mesh(new THREE.CylinderGeometry(0.52, 0.62, 0.06, 48), matteCeramic);
    collar.name = "Ceramic Collar";
    collar.position.y = 0.13;
    collar.castShadow = true;
    collar.receiveShadow = true;
    root.add(collar);

    // 3. Support Stanchion
    const stanchion = new THREE.Mesh(new THREE.CylinderGeometry(0.06, 0.09, 0.34, 24), darkTitanium);
    stanchion.name = "Support Stanchion";
    stanchion.position.y = 0.33;
    stanchion.castShadow = true;
    root.add(stanchion);

    // 4. Cradle Yoke
    const yoke = new THREE.Mesh(
      new THREE.TorusGeometry(0.62, 0.032, 16, 48, Math.PI),
      darkTitanium
    );
    yoke.name = "Cradle Yoke";
    yoke.position.y = 1.08;
    yoke.rotation.z = Math.PI;
    yoke.castShadow = true;
    root.add(yoke);

    // 5. Outer Brass Gimbal Ring
    const outerGimbal = new THREE.Group();
    outerGimbal.name = "Outer Brass Gimbal";
    outerGimbal.position.y = 1.08;
    const outerRingMesh = new THREE.Mesh(
      new THREE.TorusGeometry(0.52, 0.026, 20, 64),
      brushedBrass
    );
    outerRingMesh.castShadow = true;
    outerGimbal.add(outerRingMesh);

    // 6. Pivot Pins on Outer Gimbal
    const pinGeo = new THREE.CylinderGeometry(0.028, 0.028, 0.12, 16);
    const pinLeft = new THREE.Mesh(pinGeo, darkTitanium);
    pinLeft.rotation.z = Math.PI / 2;
    pinLeft.position.x = -0.56;
    const pinRight = pinLeft.clone();
    pinRight.position.x = 0.56;
    outerGimbal.add(pinLeft, pinRight);
    root.add(outerGimbal);
    this.proceduralOuterRing = outerGimbal;

    // 7. Inner Titanium Gimbal Ring
    const innerGimbal = new THREE.Group();
    innerGimbal.name = "Inner Titanium Gimbal";
    innerGimbal.position.y = 1.08;
    const innerRingMesh = new THREE.Mesh(
      new THREE.TorusGeometry(0.37, 0.024, 20, 56),
      matteCeramic
    );
    innerRingMesh.rotation.y = Math.PI / 2;
    innerRingMesh.castShadow = true;
    innerGimbal.add(innerRingMesh);
    root.add(innerGimbal);
    this.proceduralInnerRing = innerGimbal;

    // 8. Optical Crystal Core + 9. Inner Emitter Nucleus
    const coreGroup = new THREE.Group();
    coreGroup.name = "Optical Crystal Core";
    coreGroup.position.y = 1.08;
    const glassShell = new THREE.Mesh(new THREE.IcosahedronGeometry(0.22, 1), opticalCore);
    glassShell.castShadow = true;
    const nucleus = new THREE.Mesh(new THREE.OctahedronGeometry(0.095, 0), accentGlow);
    coreGroup.add(glassShell, nucleus);
    root.add(coreGroup);
    this.proceduralCore = coreGroup;
    this.proceduralCoreMat = accentGlow;

    this.currentModel = root;
    this.subjectGroup.add(root);
    this.cacheOriginalMaterials(root);
    this.applyShadingMode();
    this.modelHeight = 1.72;
    this.setCameraPreset("hero", true);
    this.emitModelStats("002 Studio Core (Procedural Default)");
    this.kickLoopOrRender();
  }

  public async loadGlbBuffer(buffer: ArrayBuffer, fileName: string): Promise<ModelStats> {
    return new Promise((resolve, reject) => {
      this.gltfLoader.parse(
        buffer,
        "",
        (gltf: GLTF) => {
          const stats = this.mountLoadedGltf(gltf, fileName);
          resolve(stats);
        },
        (err) => {
          reject(err instanceof Error ? err : new Error("Failed to parse GLB file."));
        }
      );
    });
  }

  public async loadGlbFromUrl(url: string, fileName: string): Promise<ModelStats> {
    return new Promise((resolve, reject) => {
      this.gltfLoader.load(
        url,
        (gltf: GLTF) => {
          const stats = this.mountLoadedGltf(gltf, fileName);
          resolve(stats);
        },
        undefined,
        (err) => {
          reject(err instanceof Error ? err : new Error("Failed to load GLB from URL."));
        }
      );
    });
  }

  private mountLoadedGltf(gltf: GLTF, fileName: string): ModelStats {
    this.clearCurrentSubject();
    this.isProceduralDefault = false;

    const model = gltf.scene || gltf.scenes?.[0];
    if (!model) {
      throw new Error("GLB file does not contain a valid 3D scene.");
    }

    this.currentModel = model;
    this.subjectGroup.add(model);

    // Initialize animations before measuring bounds so animated rigs frame in their actual pose
    this.clips = gltf.animations || [];
    if (this.clips.length > 0) {
      this.mixer = new THREE.AnimationMixer(model);
      this.activeClipIndex = 0;
      this.activeAction = this.mixer.clipAction(this.clips[0]);
      this.activeAction.timeScale = this.animSpeed;
      this.activeAction.play();
      this.mixer.update(0);
      if (!this.isAnimPlaying) {
        this.activeAction.paused = true;
      }
    }

    model.updateMatrixWorld(true);
    const skinnedBox = new THREE.Box3();
    let hasSkinnedBounds = false;
    model.traverse((node) => {
      if ((node as THREE.SkinnedMesh).isSkinnedMesh) {
        skinnedBox.expandByObject(node);
        hasSkinnedBounds = true;
      }
    });

    const skinnedSpan = hasSkinnedBounds
      ? skinnedBox.getSize(_size).length()
      : 0;
    const charBox = new THREE.Box3();
    model.traverse((node) => {
      if ((node as THREE.Mesh).isMesh) {
        const mesh = node as THREE.Mesh;
        const isNamedDome = /^(coast|sky|dome|backdrop)/i.test(mesh.name || "");
        let isOversizedDome = false;
        if (!(mesh as THREE.SkinnedMesh).isSkinnedMesh && hasSkinnedBounds && skinnedSpan > 0.001) {
          _box.setFromObject(mesh);
          isOversizedDome = _box.getSize(_size).length() > skinnedSpan * 2.4;
        }
        if (isNamedDome || isOversizedDome) {
          this.envDomeMeshes.push({ mesh, userVisible: mesh.visible });
        } else {
          charBox.expandByObject(mesh);
        }
      }
    });

    if (charBox.isEmpty()) {
      charBox.setFromObject(model);
    }

    charBox.getSize(_size);
    const origDims = {
      x: Number(_size.x.toFixed(3)),
      y: Number(_size.y.toFixed(3)),
      z: Number(_size.z.toFixed(3)),
    };

    const maxDim = Math.max(_size.x, _size.y, _size.z, 0.001);
    const targetSpan = 2.0;
    const scaleFactor = targetSpan / maxDim;
    model.scale.multiplyScalar(scaleFactor);
    model.updateMatrixWorld(true);

    // Recompute character-only bounds after scaling and ground cleanly at y = 0, centered on X/Z
    charBox.makeEmpty();
    model.traverse((node) => {
      if ((node as THREE.Mesh).isMesh) {
        const mesh = node as THREE.Mesh;
        if (!this.envDomeMeshes.some((d) => d.mesh === mesh)) {
          charBox.expandByObject(mesh);
        }
      }
    });
    if (charBox.isEmpty()) {
      charBox.setFromObject(model);
    }
    charBox.getCenter(_center);
    model.position.x -= _center.x;
    model.position.z -= _center.z;
    model.position.y -= charBox.min.y;
    model.updateMatrixWorld(true);

    charBox.makeEmpty();
    model.traverse((node) => {
      if ((node as THREE.Mesh).isMesh) {
        const mesh = node as THREE.Mesh;
        if (!this.envDomeMeshes.some((d) => d.mesh === mesh)) {
          charBox.expandByObject(mesh);
        }
      }
    });
    if (charBox.isEmpty()) {
      charBox.setFromObject(model);
    }
    charBox.getSize(_size);
    this.modelHeight = Math.max(_size.y, 0.5);

    model.traverse((node) => {
      if ((node as THREE.Mesh).isMesh) {
        const mesh = node as THREE.Mesh;
        const isDome = this.envDomeMeshes.some((d) => d.mesh === mesh);
        mesh.castShadow = !isDome;
        mesh.receiveShadow = true;
        if (isDome && this.chatStageMode) {
          mesh.visible = false;
        }
      }
    });

    this.cacheOriginalMaterials(model);
    this.applyShadingMode();
    this.scanFacialAndBoneRigs(model);
    this.cleanOutlineMouthPockets(model);

    // Helpers
    this.boxHelper = new THREE.BoxHelper(model, 0x3b82f6);
    this.boxHelper.visible = this.showBounds;
    this.scene.add(this.boxHelper);

    let hasBones = false;
    model.traverse((n) => {
      if ((n as THREE.SkinnedMesh).isSkinnedMesh) hasBones = true;
    });
    if (hasBones) {
      this.skeletonHelper = new THREE.SkeletonHelper(model);
      this.skeletonHelper.visible = this.showSkeleton;
      this.scene.add(this.skeletonHelper);
    }

    if (this.chatStageMode || this.autoFocusEnabled) {
      this.focusFaceNow(true);
    } else {
      this.setCameraPreset("hero", true);
    }

    const generator =
      gltf.asset && typeof gltf.asset.generator === "string"
        ? gltf.asset.generator
        : undefined;
    const stats = this.emitModelStats(fileName, origDims, generator);
    this.kickLoopOrRender();
    return stats;
  }

  private makeBoneState(bone: THREE.Bone): BoneOffsetState {
    const lower = bone.name.toLowerCase();
    const isLeft = /(?:\.l(?:\b|_)|_l(?:\b|_)|left|(?:0\d|eye|smile|inflate|corner|top|bot|end)l(?:_\d+|$))/.test(lower);
    const isRight = /(?:\.r(?:\b|_)|_r(?:\b|_)|right|(?:0\d|eye|smile|inflate|corner|top|bot|end)r(?:_\d+|$))/.test(lower);
    const sideSign = isLeft ? 1 : isRight ? -1 : 0;
    return {
      bone,
      lastQuat: new THREE.Quaternion(),
      hasQuat: false,
      lastPosOffset: new THREE.Vector3(),
      hasPos: false,
      sideSign,
    };
  }

  private collectDeformingBones(root: THREE.Object3D): Set<THREE.Bone> {
    const active = new Set<THREE.Bone>();
    root.traverse((node) => {
      if ((node as THREE.SkinnedMesh).isSkinnedMesh) {
        const skinned = node as THREE.SkinnedMesh;
        const bones = skinned.skeleton?.bones || [];
        const skinIndex = skinned.geometry?.getAttribute("skinIndex");
        const skinWeight = skinned.geometry?.getAttribute("skinWeight");
        if (skinIndex && skinWeight) {
          for (let i = 0; i < skinIndex.count; i++) {
            for (let k = 0; k < 4; k++) {
              const w = skinWeight.array[i * 4 + k];
              if (w > 0.04) {
                const bIdx = skinIndex.array[i * 4 + k];
                if (bones[bIdx]) active.add(bones[bIdx]);
              }
            }
          }
        } else {
          for (const b of bones) active.add(b);
        }
      }
    });
    return active;
  }

  private scanFacialAndBoneRigs(root: THREE.Object3D): void {
    const seenNames = new Set<string>();
    const deformBones = this.collectDeformingBones(root);
    const allBones: THREE.Bone[] = [];

    root.traverse((node) => {
      if ((node as THREE.Bone).isBone) {
        allBones.push(node as THREE.Bone);
      }

      if ((node as THREE.Mesh).isMesh) {
        const mesh = node as THREE.Mesh;
        const dict = mesh.morphTargetDictionary;
        const influences = mesh.morphTargetInfluences;
        if (!dict || !influences) return;

        for (const [rawName, index] of Object.entries(dict)) {
          seenNames.add(rawName);
          const name = rawName.toLowerCase();

          if (
            /(mouth.*open|jaw.*open|viseme_aa|viseme_a\b|vrc\.v_aa|fcl_mth_a\b|mth_a\b|^aa$|^ah$|^a$|あ)/.test(
              name
            )
          ) {
            this.mouthOpenBindings.push({ influences, index, weight: 0.92 });
          } else if (
            /(viseme_oh|viseme_ou|vrc\.v_oh|vrc\.v_ou|fcl_mth_o|fcl_mth_u|mth_o|mth_u|^oh$|^oo$|^ou$|お|う)/.test(
              name
            )
          ) {
            this.mouthRoundBindings.push({ influences, index, weight: 0.78 });
          }

          if (/(blink|eye_close|fcl_eye_close|eye_blink|まばたき)/.test(name)) {
            this.blinkBindings.push({ influences, index, weight: 1.0 });
          }

          if (/(joy|happy|smile|laugh|fun|fcl_all_joy|fcl_mth_smile|笑い|にっこり)/.test(name)) {
            this.expressionBindings.happy.push({ influences, index, weight: 0.85 });
          }
          if (/(excit|thrill|star|sparkl|fun|joy)/.test(name)) {
            this.expressionBindings.excited.push({ influences, index, weight: 0.9 });
          }
          if (/(sad|sorrow|cry|tear|frown|fcl_all_sorrow|悲し)/.test(name)) {
            this.expressionBindings.sad.push({ influences, index, weight: 0.85 });
          }
          if (/(surpris|shock|wide|amaze|fcl_all_surprised|びっくり)/.test(name)) {
            this.expressionBindings.surprised.push({ influences, index, weight: 0.9 });
          }
          if (/(angry|mad|furious|glare|scowl|fcl_all_angry|怒)/.test(name)) {
            this.expressionBindings.angry.push({ influences, index, weight: 0.88 });
          }
          if (/(confus|puzzl|doubt|question|brow_up|think)/.test(name)) {
            this.expressionBindings.confused.push({ influences, index, weight: 0.8 });
          }
          if (/(shy|blush|embarrass|trouble|照れ)/.test(name)) {
            this.expressionBindings.shy.push({ influences, index, weight: 0.8 });
          }
        }
      }
    });

    // Fallback for generic mouth morph names
    if (this.mouthOpenBindings.length === 0) {
      root.traverse((node) => {
        if ((node as THREE.Mesh).isMesh) {
          const mesh = node as THREE.Mesh;
          const dict = mesh.morphTargetDictionary;
          const influences = mesh.morphTargetInfluences;
          if (!dict || !influences) return;
          for (const [rawName, index] of Object.entries(dict)) {
            const name = rawName.toLowerCase();
            if (/(mouth|jaw|lip)/.test(name) && !/(smile|sad|frown|corner)/.test(name)) {
              this.mouthOpenBindings.push({ influences, index, weight: 0.75 });
            }
          }
        }
      });
    }

    // Order bones so vertex-deforming bones always win over non-deforming control bones
    const orderedBones = [
      ...allBones.filter((b) => deformBones.has(b)),
      ...allBones.filter((b) => !deformBones.has(b)),
    ];

    for (const bone of orderedBones) {
      const lower = bone.name.toLowerCase();
      if (/(?:_end(?:l|r|x)?(?:_|$)|_ref(?:l|r|x)?(?:_|$)|offset|retain|scale_fix)/.test(lower)) continue;

      if (!this.headBoneState && /^(c_)?head([.x_]|$)|mixamorighead|bip01_head|j_bip_c_head/.test(lower)) {
        if (deformBones.has(bone) || !lower.startsWith("c_")) {
          this.headBoneState = this.makeBoneState(bone);
        }
      } else if (!this.neckBoneState && /^(c_)?neck([.x_]|$)|mixamorigneck|bip01_neck|j_bip_c_neck/.test(lower)) {
        if (deformBones.has(bone) || !lower.startsWith("c_")) {
          this.neckBoneState = this.makeBoneState(bone);
        }
      } else if (!this.jawBoneState && /(jawbone|jaw|chin_01)/.test(lower)) {
        this.jawBoneState = this.makeBoneState(bone);
      }

      if (!this.eyeLeftBone && /(^|\.)c?_?eye(\.|_)?l(\.|_|$)|eye_l\b|lefteye/.test(lower)) {
        this.eyeLeftBone = bone;
        this.eyeLeftState = this.makeBoneState(bone);
      } else if (!this.eyeRightBone && /(^|\.)c?_?eye(\.|_)?r(\.|_|$)|eye_r\b|righteye/.test(lower)) {
        this.eyeRightBone = bone;
        this.eyeRightState = this.makeBoneState(bone);
      }

      if (deformBones.has(bone) || deformBones.size === 0) {
        if (/^c_eyelid_top_0\d/.test(lower)) {
          this.eyelidTopBones.push(this.makeBoneState(bone));
        } else if (/^c_eyebrow_(?:0\d|01_end)/.test(lower)) {
          this.eyebrowBones.push(this.makeBoneState(bone));
        } else if (/lips_smile/.test(lower)) {
          this.lipSmileBones.push(this.makeBoneState(bone));
        } else if (/lips_bot/.test(lower)) {
          this.lipBotBones.push(this.makeBoneState(bone));
        } else if (/lips_top/.test(lower)) {
          this.lipTopBones.push(this.makeBoneState(bone));
        }
      }
    }

    if (this.eyeLeftBone && this.eyeRightBone) {
      this.eyeLeftBone.getWorldPosition(_eyeLWorld);
      this.eyeRightBone.getWorldPosition(_eyeRWorld);
      const d = _eyeLWorld.distanceTo(_eyeRWorld);
      if (d > 0.015 && d < 0.8) {
        this.eyeDist = d;
      }
    }

    this.allMorphNames = Array.from(seenNames);
  }

  /**
   * Inverted-hull anime outline meshes (*_OL) often wrap inside the mouth cavity too;
   * when the jaw opens, those inner-mouth outline faces occlude the pink mouth interior.
   * Removing only outline triangles bound strictly to lip/teeth/tongue bones keeps all outer outlines intact.
   */
  private cleanOutlineMouthPockets(root: THREE.Object3D): void {
    root.traverse((node) => {
      if (!(node as THREE.SkinnedMesh).isSkinnedMesh) return;
      const mesh = node as THREE.SkinnedMesh;
      const matName = Array.isArray(mesh.material)
        ? mesh.material.map((m) => m.name || "").join(" ")
        : mesh.material?.name || "";
      const isOutline = /(_ol\b|_ol_\d+$|outline)/i.test(mesh.name) || /(_ol\b|outline)/i.test(matName);
      if (!isOutline) return;

      const geom = mesh.geometry;
      const index = geom?.getIndex();
      const skinIndex = geom?.getAttribute("skinIndex");
      const skinWeight = geom?.getAttribute("skinWeight");
      const bones = mesh.skeleton?.bones || [];
      if (!index || !skinIndex || !skinWeight || bones.length === 0) return;

      const isMouthBone = bones.map((b) => /(lips_|teeth_|tongue)/i.test(b.name));
      const vertCount = skinIndex.count;
      const isMouthVert = new Uint8Array(vertCount);
      let anyMouthVert = false;

      for (let v = 0; v < vertCount; v++) {
        let mouthWeight = 0;
        const idx0 = skinIndex.getX(v);
        const idx1 = skinIndex.getY(v);
        const idx2 = skinIndex.getZ(v);
        const idx3 = skinIndex.getW(v);
        if (isMouthBone[idx0]) mouthWeight += skinWeight.getX(v);
        if (isMouthBone[idx1]) mouthWeight += skinWeight.getY(v);
        if (isMouthBone[idx2]) mouthWeight += skinWeight.getZ(v);
        if (isMouthBone[idx3]) mouthWeight += skinWeight.getW(v);
        if (mouthWeight > 0.35) {
          isMouthVert[v] = 1;
          anyMouthVert = true;
        }
      }
      if (!anyMouthVert) return;

      const pos = geom?.getAttribute("position");
      const kept: number[] = [];
      let dropped = 0;
      for (let i = 0; i < index.count; i += 3) {
        const a = index.getX(i);
        const b = index.getX(i + 1);
        const c = index.getX(i + 2);
        const mouthCount = isMouthVert[a] + isMouthVert[b] + isMouthVert[c];
        let dropTri = mouthCount === 3;
        if (!dropTri && mouthCount >= 2 && pos) {
          const cx = (pos.getX(a) + pos.getX(b) + pos.getX(c)) / 3;
          const cz = (pos.getZ(a) + pos.getZ(b) + pos.getZ(c)) / 3;
          if (Math.abs(cx) < 0.06 && cz > 0.14) {
            dropTri = true;
          }
        }
        if (dropTri) {
          dropped += 1;
        } else {
          kept.push(a, b, c);
        }
      }

      if (dropped > 0) {
        geom.setIndex(kept);
      }
    });
  }

  private cacheOriginalMaterials(root: THREE.Object3D): void {
    root.traverse((node) => {
      if ((node as THREE.Mesh).isMesh) {
        const mesh = node as THREE.Mesh;
        if (!this.originalMaterials.has(mesh)) {
          this.originalMaterials.set(mesh, mesh.material);
        }
      }
    });
  }

  private applyShadingMode(): void {
    if (!this.currentModel) return;
    this.currentModel.traverse((node) => {
      if ((node as THREE.Mesh).isMesh) {
        const mesh = node as THREE.Mesh;
        const orig = this.originalMaterials.get(mesh);
        if (this.shadingMode === "pbr" && orig) {
          mesh.material = orig;
        } else if (this.shadingMode === "clay") {
          mesh.material = this.clayMaterial;
        } else if (this.shadingMode === "wireframe") {
          mesh.material = this.wireframeMaterial;
        } else if (this.shadingMode === "normals") {
          mesh.material = this.normalsMaterial;
        }
      }
    });
  }

  private emitModelStats(
    fileName: string,
    origDims?: { x: number; y: number; z: number },
    generator?: string
  ): ModelStats {
    let meshCount = 0;
    let vertexCount = 0;
    let triangleCount = 0;
    const materialSet = new Set<THREE.Material>();
    const meshes: MeshNodeInfo[] = [];

    if (this.currentModel) {
      this.currentModel.traverse((node) => {
        if ((node as THREE.Mesh).isMesh) {
          const mesh = node as THREE.Mesh;
          meshCount += 1;
          const geom = mesh.geometry;
          const pos = geom?.getAttribute("position");
          const verts = pos ? pos.count : 0;
          const tris = geom?.index
            ? Math.floor(geom.index.count / 3)
            : Math.floor(verts / 3);
          vertexCount += verts;
          triangleCount += tris;

          if (Array.isArray(mesh.material)) {
            mesh.material.forEach((m) => materialSet.add(m));
          } else if (mesh.material) {
            materialSet.add(mesh.material);
          }

          meshes.push({
            uuid: mesh.uuid,
            name: mesh.name || `Mesh ${meshCount}`,
            vertices: verts,
            triangles: tris,
            visible: mesh.visible,
          });
        }
      });
    }

    let dimensions = origDims;
    if (!dimensions && this.currentModel) {
      _box.setFromObject(this.currentModel);
      _box.getSize(_size);
      dimensions = {
        x: Number(_size.x.toFixed(2)),
        y: Number(_size.y.toFixed(2)),
        z: Number(_size.z.toFixed(2)),
      };
    }

    const boneControlsCount =
      (this.jawBoneState ? 1 : 0) +
      this.eyelidTopBones.length +
      this.eyelidBotBones.length +
      this.eyebrowBones.length +
      this.lipSmileBones.length +
      this.lipBotBones.length +
      this.lipTopBones.length +
      this.cheekBones.length;

    const hasMorphTargets = this.allMorphNames.length > 0;
    const hasFacialBones = boneControlsCount > 0;
    const missingControls: string[] = [];
    if (this.mouthOpenBindings.length === 0) missingControls.push("Morph targets: viseme_aa / mouth_open");
    if (this.mouthRoundBindings.length === 0) missingControls.push("Morph targets: viseme_oh / mouth_round");
    if (this.blinkBindings.length === 0) missingControls.push("Morph targets: blink / eye_close");
    if (this.expressionBindings.happy.length === 0) missingControls.push("Morph targets: joy / smile");
    if (this.expressionBindings.sad.length === 0) missingControls.push("Morph targets: sorrow / sad");
    if (this.expressionBindings.surprised.length === 0) missingControls.push("Morph targets: surprised / wide");
    if (this.expressionBindings.angry.length === 0) missingControls.push("Morph targets: angry / scowl");
    if (this.expressionBindings.shy.length === 0) missingControls.push("Morph targets: shy / blush");

    const activeMode: FacialCapabilities["activeMode"] =
      hasMorphTargets && hasFacialBones
        ? "blendshapes+bones"
        : hasMorphTargets
        ? "blendshapes"
        : hasFacialBones
        ? "bones-only"
        : "none";

    const exprMorphCount =
      this.expressionBindings.happy.length +
      this.expressionBindings.excited.length +
      this.expressionBindings.sad.length +
      this.expressionBindings.surprised.length +
      this.expressionBindings.angry.length +
      this.expressionBindings.confused.length +
      this.expressionBindings.shy.length;

    const stats: ModelStats = {
      isProceduralDefault: this.isProceduralDefault,
      fileName,
      meshCount,
      vertexCount,
      triangleCount,
      materialCount: materialSet.size,
      dimensions: dimensions || { x: 0, y: 0, z: 0 },
      animations: this.clips.map((c, index) => ({
        index,
        name: c.name || `Animation ${index + 1}`,
        duration: Number(c.duration.toFixed(2)),
      })),
      meshes,
      morphStats: {
        mouth:
          this.mouthOpenBindings.length +
          this.mouthRoundBindings.length +
          (this.jawBoneState ? 1 : 0) +
          this.lipBotBones.length,
        blink: this.blinkBindings.length + this.eyelidTopBones.length,
        expression:
          exprMorphCount +
          this.eyebrowBones.length +
          this.lipSmileBones.length +
          this.cheekBones.length,
        targetNames: this.allMorphNames.slice(0, 24),
        facialCapabilities: {
          hasMorphTargets,
          morphTargetCount: this.allMorphNames.length,
          hasFacialBones,
          boneControlsCount,
          missingControls,
          activeMode,
        },
      },
      generator,
    };

    this.callbacks.onStatsChange?.(stats);
    return stats;
  }

  public setExpression(expression: ExpressionPreset): void {
    this.activeExpression = expression;
    this.kickLoopOrRender();
  }

  public setSpeakingState(speaking: boolean, rms = 0): void {
    this.isSpeaking = speaking;
    this.targetLipLevel = speaking ? THREE.MathUtils.clamp(rms, 0.12, 1.0) : 0;
    this.kickLoopOrRender();
  }

  public setConversationMood(mood: ConversationMood): void {
    this.activeMood = mood;
    this.kickLoopOrRender();
  }

  public setAutoFocus(enabled: boolean): void {
    this.autoFocusEnabled = enabled;
    if (enabled) {
      this.focusFaceNow(false);
    }
    this.kickLoopOrRender();
  }

  public setChatStageMode(active: boolean): void {
    this.chatStageMode = active;
    for (const dome of this.envDomeMeshes) {
      dome.mesh.visible = active ? false : dome.userVisible;
    }
    if (this.particlePoints) {
      this.particlePoints.visible = active || this.activeMood !== "normal";
    }
    if (active) {
      this.autoFocusEnabled = true;
      this.focusFaceNow(false);
    } else {
      this.setBackdrop(this.backdrop);
    }
    this.kickLoopOrRender();
  }

  public setFloatingPipMode(active: boolean): void {
    this.setChatStageMode(active);
  }

  public focusFaceNow(immediate = false): void {
    if (this.chatStageMode) {
      this.computeChatCameraPose(_vec3A, _vec3B);
    } else {
      this.computeFaceCameraPose(_vec3A, _vec3B);
    }
    if (immediate) {
      this.camera.position.copy(_vec3A);
      this.controls.target.copy(_vec3B);
      this.controls.update();
      this.cameraTransition.active = false;
      this.requestRender();
    } else {
      this.cameraTransition.targetPos.copy(_vec3A);
      this.cameraTransition.targetLook.copy(_vec3B);
      this.cameraTransition.active = true;
      this.kickLoopOrRender();
    }
  }

  public setBackdrop(theme: BackdropTheme): void {
    this.backdrop = theme;
    const cfg = BACKDROP_CONFIG[theme];
    if (!this.chatStageMode) {
      this.scene.background = new THREE.Color(cfg.bg);
      this.scene.fog = new THREE.FogExp2(cfg.bg, cfg.fogDensity);
    }
    const contactMat = this.contactPlane.material as THREE.MeshBasicMaterial;
    contactMat.opacity = theme === "alabaster" ? 0.25 : 0.48;
    this.rebuildGrid();
    this.requestRender();
  }

  public setExposure(exposure: number): void {
    this.renderer.toneMappingExposure = THREE.MathUtils.clamp(exposure, 0.4, 2.2);
    this.requestRender();
  }

  public setShadingMode(mode: ShadingMode): void {
    this.shadingMode = mode;
    this.applyShadingMode();
    this.requestRender();
  }

  public setShowGrid(visible: boolean): void {
    this.showGrid = visible;
    if (this.gridHelper) this.gridHelper.visible = visible;
    this.requestRender();
  }

  public setShowBounds(visible: boolean): void {
    this.showBounds = visible;
    if (this.boxHelper) {
      this.boxHelper.update();
      this.boxHelper.visible = visible;
    }
    this.requestRender();
  }

  public setShowSkeleton(visible: boolean): void {
    this.showSkeleton = visible;
    if (this.skeletonHelper) {
      this.skeletonHelper.visible = visible;
    }
    this.requestRender();
  }

  public setAutoRotate(enabled: boolean): void {
    this.autoRotate = enabled && !this.isSoftwareGl;
    this.controls.autoRotate = this.autoRotate;
    this.controls.autoRotateSpeed = 1.6;
    this.kickLoopOrRender();
  }

  public toggleMeshVisibility(uuid: string): void {
    if (!this.currentModel) return;
    const target = this.currentModel.getObjectByProperty("uuid", uuid);
    if (target) {
      target.visible = !target.visible;
      const domeEntry = this.envDomeMeshes.find((d) => d.mesh === target);
      if (domeEntry) domeEntry.userVisible = target.visible;
      this.requestRender();
    }
  }

  public selectAnimationClip(index: number): void {
    if (!this.mixer || index < 0 || index >= this.clips.length) return;
    const nextClip = this.clips[index];
    const nextAction = this.mixer.clipAction(nextClip);
    if (this.activeAction && this.activeAction !== nextAction) {
      this.activeAction.fadeOut(0.25);
    }
    nextAction.reset();
    nextAction.timeScale = this.animSpeed;
    nextAction.fadeIn(0.25).play();
    if (!this.isAnimPlaying) {
      nextAction.paused = true;
    }
    this.activeAction = nextAction;
    this.activeClipIndex = index;
    this.kickLoopOrRender();
  }

  public setAnimationPlaying(playing: boolean): void {
    this.isAnimPlaying = playing;
    if (this.activeAction) {
      this.activeAction.paused = !playing;
    }
    this.kickLoopOrRender();
  }

  public setAnimationSpeed(speed: number): void {
    this.animSpeed = speed;
    if (this.activeAction) {
      this.activeAction.timeScale = speed;
    }
  }

  public scrubAnimation(timeSeconds: number): void {
    if (!this.activeAction || !this.mixer) return;
    const wasPaused = this.activeAction.paused;
    this.activeAction.paused = false;
    this.activeAction.time = timeSeconds;
    this.mixer.update(0);
    this.activeAction.paused = wasPaused;
    this.requestRender();
  }

  private computeFaceBasis(): void {
    _faceForward.set(0, 0, 1);
    _faceRight.set(1, 0, 0);
    _faceUp.set(0, 1, 0);

    if (this.headBoneState) {
      this.headBoneState.bone.getWorldPosition(_headWorld);
    } else {
      _headWorld.set(0, this.modelHeight * 0.78, 0);
    }

    if (this.eyeLeftBone && this.eyeRightBone) {
      this.eyeLeftBone.getWorldPosition(_eyeLWorld);
      this.eyeRightBone.getWorldPosition(_eyeRWorld);
      _vec3C.copy(_eyeLWorld).add(_eyeRWorld).multiplyScalar(0.5);

      // Forward vector from head center toward midpoint of eyes (horizontal)
      _faceForward.copy(_vec3C).sub(_headWorld);
      _faceForward.y = 0;
      if (_faceForward.lengthSq() > 0.00001) {
        _faceForward.normalize();
      } else {
        _faceForward.set(0, 0, 1);
      }

      // Right vector (character left = +X) from eyeR -> eyeL
      _faceRight.copy(_eyeLWorld).sub(_eyeRWorld);
      if (_faceRight.lengthSq() > 0.00001) {
        _faceRight.normalize();
      } else {
        _faceRight.crossVectors(_worldUp, _faceForward).normalize();
      }

      _faceUp.crossVectors(_faceForward, _faceRight).normalize();
      _faceAnchor.copy(_vec3C).addScaledVector(_worldUp, -this.modelHeight * 0.025);
    } else {
      _faceAnchor.copy(_headWorld).addScaledVector(_worldUp, this.modelHeight * 0.02);
    }
  }

  private computeChatCameraPose(outPos: THREE.Vector3, outLook: THREE.Vector3): void {
    if (this.currentModel) {
      this.currentModel.updateMatrixWorld(true);
    }
    this.computeFaceBasis();

    if (this.isProceduralDefault) {
      outLook.set(0, 1.02, 0);
      outPos.set(0.75, 1.24, 2.15);
      return;
    }

    const H = this.modelHeight;
    // Waist-up default (zoom = 0) smoothly zooms closer toward chest-and-face when speaking or expressing emotion (zoom = 1)
    // Keeping top of head/hat comfortably uncropped (~1.05 * H) and face near the upper-middle area of the screen
    const zoom = this.chatZoomBlend;
    const baseTargetY = THREE.MathUtils.lerp(H * 0.62, H * 0.69, zoom);
    const span = THREE.MathUtils.lerp(H * 0.88, H * 0.72, zoom);

    outLook.set(_faceAnchor.x, baseTargetY, _faceAnchor.z);

    const vFovRad = THREE.MathUtils.degToRad(this.camera.fov);
    const tanHalfFov = Math.tan(vFovRad / 2);
    const aspect = Math.max(this.camera.aspect, 0.38);

    const distV = (span * 0.5) / tanHalfFov;
    const distH = (span * 0.38) / (tanHalfFov * aspect);
    const optimalDist = Math.max(distV, distH);

    outPos
      .copy(outLook)
      .addScaledVector(_faceForward, optimalDist)
      .addScaledVector(_worldUp, H * 0.03);
  }

  private computeFaceCameraPose(outPos: THREE.Vector3, outLook: THREE.Vector3): void {
    if (this.currentModel) {
      this.currentModel.updateMatrixWorld(true);
    }
    this.computeFaceBasis();

    if (this.isProceduralDefault) {
      outLook.set(0, 1.08, 0);
      outPos.set(0.95, 1.25, 1.55);
      return;
    }

    outLook.copy(_faceAnchor);
    const faceSpan = Math.max(this.eyeDist * 6.2, this.modelHeight * 0.28, 0.44);
    const vFovRad = THREE.MathUtils.degToRad(this.camera.fov);
    const tanHalfFov = Math.tan(vFovRad / 2);
    const aspect = Math.max(this.camera.aspect, 0.35);

    const distV = (faceSpan * 0.5) / tanHalfFov;
    const distH = (faceSpan * 0.5) / (tanHalfFov * aspect);
    const optimalDist = Math.max(distV, distH) * 1.1;

    outPos
      .copy(_faceAnchor)
      .addScaledVector(_faceForward, optimalDist)
      .addScaledVector(_worldUp, faceSpan * 0.06);
  }

  public setCameraPreset(preset: CameraPreset, immediate = false): void {
    if (preset === "portrait") {
      this.autoFocusEnabled = true;
      this.focusFaceNow(immediate);
      return;
    }

    this.autoFocusEnabled = false;
    let midY = this.modelHeight * 0.52;
    let span = Math.max(this.modelHeight, 1.6);

    if (this.currentModel && !this.isProceduralDefault) {
      this.currentModel.updateMatrixWorld(true);
      _box.setFromObject(this.currentModel);
      _box.getCenter(_center);
      _box.getSize(_size);
      midY = _center.y;
      span = Math.max(_size.y, _size.x * 1.1, 1.5);
    }

    const vFovRad = THREE.MathUtils.degToRad(this.camera.fov);
    const tanHalfFov = Math.tan(vFovRad / 2);
    const aspect = Math.max(this.camera.aspect, 0.35);
    const distV = (span * 0.55) / tanHalfFov;
    const distH = (span * 0.42) / (tanHalfFov * aspect);
    const dist = Math.max(distV, distH, 2.1);

    this.computeFaceBasis();

    if (preset === "hero") {
      _vec3A
        .set(0, midY + dist * 0.14, 0)
        .addScaledVector(_faceForward, dist * 0.88)
        .addScaledVector(_faceRight, dist * 0.36);
      _vec3B.set(0, midY, 0);
    } else if (preset === "front") {
      _vec3A.set(0, midY, 0).addScaledVector(_faceForward, dist);
      _vec3B.set(0, midY, 0);
    } else if (preset === "side") {
      _vec3A.set(0, midY, 0).addScaledVector(_faceRight, dist);
      _vec3B.set(0, midY, 0);
    } else {
      _vec3A.set(0, dist * 1.25, 0.01);
      _vec3B.set(0, midY * 0.5, 0);
    }

    if (immediate) {
      this.camera.position.copy(_vec3A);
      this.controls.target.copy(_vec3B);
      this.controls.update();
      this.cameraTransition.active = false;
      this.requestRender();
    } else {
      this.cameraTransition.targetPos.copy(_vec3A);
      this.cameraTransition.targetLook.copy(_vec3B);
      this.cameraTransition.active = true;
      this.kickLoopOrRender();
    }
  }

  public captureSnapshot(): string {
    this.renderer.render(this.scene, this.camera);
    return this.renderer.domElement.toDataURL("image/png");
  }

  private needsContinuousLoop(): boolean {
    const hasActiveGlbAnim = Boolean(
      this.mixer && this.activeAction && this.isAnimPlaying && this.clips.length > 0
    );
    const hasProceduralMotion = this.isProceduralDefault && this.isAnimPlaying;
    const hasActiveExpression =
      this.isSpeaking ||
      this.smoothedLipLevel > 0.01 ||
      this.activeExpression !== "neutral" ||
      this.activeMood !== "normal" ||
      this.autoFocusEnabled ||
      this.chatStageMode ||
      (!this.isSoftwareGl && Boolean(this.currentModel && !this.isProceduralDefault));
    return (
      hasActiveGlbAnim ||
      hasProceduralMotion ||
      hasActiveExpression ||
      this.autoRotate ||
      this.cameraTransition.active
    );
  }

  private stopLoop(): void {
    if (this.frameId) {
      cancelAnimationFrame(this.frameId);
      clearTimeout(this.frameId);
      this.frameId = 0;
    }
  }

  private kickLoopOrRender(): void {
    if (this.disposed) return;
    if (this.needsContinuousLoop()) {
      if (!this.frameId) {
        this.clock.getDelta();
        this.tick();
      }
    } else {
      this.requestRender();
    }
  }

  private afterDraw(cb: () => void): void {
    const gl = this.renderer.getContext() as WebGL2RenderingContext;
    if (typeof gl.fenceSync !== "function") {
      this.frameId = window.setTimeout(cb, 80);
      return;
    }
    const sync = gl.fenceSync(gl.SYNC_GPU_COMMANDS_COMPLETE, 0);
    gl.flush();
    const poll = () => {
      if (this.disposed) return;
      const state = sync ? gl.getSyncParameter(sync, gl.SYNC_STATUS) : gl.SIGNALED;
      if (state === gl.UNSIGNALED) {
        this.frameId = window.setTimeout(poll, 5);
      } else {
        if (sync) gl.deleteSync(sync);
        this.frameId = window.setTimeout(cb, 80);
      }
    };
    this.frameId = window.setTimeout(poll, 5);
  }

  private revertBoneOffset(state: BoneOffsetState | null): void {
    if (!state) return;
    if (state.hasPos) {
      state.bone.position.sub(state.lastPosOffset);
      state.lastPosOffset.set(0, 0, 0);
      state.hasPos = false;
    }
    if (state.hasQuat) {
      _tmpQuatA.copy(state.lastQuat).invert();
      state.bone.quaternion.multiply(_tmpQuatA);
      state.lastQuat.identity();
      state.hasQuat = false;
    }
  }

  private revertAllFacialBones(): void {
    this.revertBoneOffset(this.jawBoneState);
    this.revertBoneOffset(this.headBoneState);
    this.revertBoneOffset(this.neckBoneState);
    this.revertBoneOffset(this.eyeLeftState);
    this.revertBoneOffset(this.eyeRightState);
    for (const s of this.eyelidTopBones) this.revertBoneOffset(s);
    for (const s of this.eyelidBotBones) this.revertBoneOffset(s);
    for (const s of this.eyebrowBones) this.revertBoneOffset(s);
    for (const s of this.lipSmileBones) this.revertBoneOffset(s);
    for (const s of this.lipBotBones) this.revertBoneOffset(s);
    for (const s of this.lipTopBones) this.revertBoneOffset(s);
    for (const s of this.cheekBones) this.revertBoneOffset(s);
  }

  private applyWorldDeltaToBone(
    state: BoneOffsetState | null,
    worldPosDelta: THREE.Vector3 | null,
    worldRotAxis: THREE.Vector3 | null,
    worldRotAngle: number
  ): void {
    if (!state || !state.bone.parent) return;
    const parent = state.bone.parent;
    parent.updateWorldMatrix(true, false);

    if (worldPosDelta && worldPosDelta.lengthSq() > 1e-12) {
      state.bone.getWorldPosition(_vec3A);
      _vec3B.copy(_vec3A).add(worldPosDelta);
      _tmpMat4.copy(parent.matrixWorld).invert();
      _vec3A.applyMatrix4(_tmpMat4);
      _vec3B.applyMatrix4(_tmpMat4);
      _vec3B.sub(_vec3A);
      if (state.hasPos) {
        state.lastPosOffset.add(_vec3B);
      } else {
        state.lastPosOffset.copy(_vec3B);
        state.hasPos = true;
      }
      state.bone.position.add(_vec3B);
    }

    if (worldRotAxis && Math.abs(worldRotAngle) > 1e-5) {
      parent.getWorldQuaternion(_tmpQuatA);
      _tmpQuatB.setFromAxisAngle(worldRotAxis, worldRotAngle);
      _tmpQuatC.copy(_tmpQuatA).invert().multiply(_tmpQuatB).multiply(_tmpQuatA);
      // Apply in parent-local basis BEFORE bone.quaternion: q' = localDelta * q, stored cumulatively as right-multiplier
      _tmpQuatA.copy(state.bone.quaternion).invert().multiply(_tmpQuatC).multiply(state.bone.quaternion);
      if (state.hasQuat) {
        state.lastQuat.multiply(_tmpQuatA);
      } else {
        state.lastQuat.copy(_tmpQuatA);
        state.hasQuat = true;
      }
      state.bone.quaternion.multiply(_tmpQuatA);
    }
  }

  private updateFaceAndSpeech(delta: number): void {
    const elapsed = this.clock.elapsedTime;
    if (this.currentModel) {
      this.currentModel.updateMatrixWorld(true);
    }
    this.computeFaceBasis();

    // Smooth RMS + natural syllable oscillation while speaking
    if (this.isSpeaking) {
      this.lipPhase += delta * 14.0;
      const syllabicMod = 0.6 + 0.4 * Math.sin(this.lipPhase) * Math.cos(this.lipPhase * 0.43);
      const desired = THREE.MathUtils.clamp(this.targetLipLevel * syllabicMod, 0.14, 1);
      this.smoothedLipLevel = THREE.MathUtils.damp(this.smoothedLipLevel, desired, 22, delta);
    } else {
      this.smoothedLipLevel = THREE.MathUtils.damp(this.smoothedLipLevel, 0, 18, delta);
    }

    // Smooth expression blend weights across all 8 expressions
    const keys: Array<Exclude<ExpressionPreset, "neutral">> = [
      "happy",
      "excited",
      "sad",
      "surprised",
      "angry",
      "confused",
      "shy",
    ];
    for (const key of keys) {
      const target = this.activeExpression === key ? 1 : 0;
      this.expressionWeights[key] = THREE.MathUtils.damp(this.expressionWeights[key], target, 6.5, delta);
      if (target === 0 && this.expressionWeights[key] < 0.002) {
        this.expressionWeights[key] = 0;
      }
    }
    const wHappy = this.expressionWeights.happy;
    const wExcited = this.expressionWeights.excited;
    const wSad = this.expressionWeights.sad;
    const wSurprised = this.expressionWeights.surprised;
    const wAngry = this.expressionWeights.angry;
    const wConfused = this.expressionWeights.confused;
    const wShy = this.expressionWeights.shy;

    // Gentle automatic natural eye blink every 3.4 - 5.6 seconds
    if (this.blinkProgress < 0 && elapsed >= this.nextBlinkAt) {
      this.blinkProgress = 0;
    }
    let blinkAmount = 0;
    if (this.blinkProgress >= 0) {
      this.blinkProgress += delta / 0.17;
      if (this.blinkProgress >= 1) {
        this.blinkProgress = -1;
        this.nextBlinkAt = elapsed + 3.4 + (Math.sin(elapsed * 5.7) + 1) * 1.1;
      } else {
        blinkAmount = Math.sin(this.blinkProgress * Math.PI);
      }
    }

    // 1) Apply morph targets if the loaded GLB includes blendshapes (kept subtle)
    const mouthOpenVal = Math.max(this.smoothedLipLevel * 0.58, wSurprised * 0.22);
    const mouthRoundVal = this.isSpeaking
      ? THREE.MathUtils.clamp(
          this.smoothedLipLevel * 0.5 * (0.45 + 0.55 * Math.max(0, Math.cos(this.lipPhase * 0.7))),
          0,
          1
        )
      : wSurprised * 0.24;
    for (const b of this.mouthOpenBindings) {
      b.influences[b.index] = THREE.MathUtils.clamp(mouthOpenVal * b.weight, 0, 1);
    }
    for (const b of this.mouthRoundBindings) {
      b.influences[b.index] = THREE.MathUtils.clamp(mouthRoundVal * b.weight, 0, 1);
    }
    for (const b of this.blinkBindings) {
      b.influences[b.index] = THREE.MathUtils.clamp(blinkAmount * b.weight, 0, 1);
    }
    for (const key of keys) {
      const val = this.expressionWeights[key];
      for (const b of this.expressionBindings[key]) {
        b.influences[b.index] = THREE.MathUtils.clamp(val * b.weight * 0.55, 0, 1);
      }
    }

    // 2) Refined, readable anime facial bone offsets (Neutral = zero offsets except natural blink)
    const unit = this.eyeDist;

    // Jaw + direct lip parting: jaw rotation alone barely separates lips on this rig, so pair gentle jaw with upper/lower lip bones
    const jawAngle = Math.max(this.smoothedLipLevel * 0.041, wSurprised * 0.032, wExcited * 0.011);
    if (jawAngle > 0.002 && this.jawBoneState) {
      this.applyWorldDeltaToBone(this.jawBoneState, null, _faceRight, jawAngle);
    }

    const lipTopLift =
      (Math.max(this.smoothedLipLevel * 0.018, wSurprised * 0.026, wExcited * 0.009)) * unit;
    const lipBotDrop =
      (Math.max(this.smoothedLipLevel * 0.024, wSurprised * 0.032, wExcited * 0.011)) * unit;
    if (lipTopLift > 1e-5 && this.lipTopBones.length > 0) {
      _vec3C.copy(_faceUp).multiplyScalar(lipTopLift);
      for (const lip of this.lipTopBones) {
        this.applyWorldDeltaToBone(lip, _vec3C, null, 0);
      }
    }
    if (lipBotDrop > 1e-5 && this.lipBotBones.length > 0) {
      _vec3C.copy(_faceUp).multiplyScalar(-lipBotDrop);
      for (const lip of this.lipBotBones) {
        this.applyWorldDeltaToBone(lip, _vec3C, null, 0);
      }
    }

    // Gaze: subtle downward glance on Shy/Sad; zero upward pitch so bottom iris stays tucked inside eye socket
    const eyePitch = wShy * 0.036 + wSad * 0.022;
    const eyeYaw = wShy * 0.032;
    if (Math.abs(eyePitch) > 1e-4) {
      this.applyWorldDeltaToBone(this.eyeLeftState, null, _faceRight, eyePitch);
      this.applyWorldDeltaToBone(this.eyeRightState, null, _faceRight, eyePitch);
    }
    if (Math.abs(eyeYaw) > 1e-4) {
      this.applyWorldDeltaToBone(this.eyeLeftState, null, _faceUp, eyeYaw);
      this.applyWorldDeltaToBone(this.eyeRightState, null, _faceUp, eyeYaw);
    }

    // Eyelids: natural blink + expressive upper-lid aperture; lower lid kept stationary so it never clips through Eye_001/Eye_002
    const lidExprOffset =
      wShy * 0.068 +
      wSad * 0.091 +
      wAngry * 0.084 -
      wSurprised * 0.101 -
      wExcited * 0.054 -
      wHappy * 0.021;
    const topLidPitch = lidExprOffset * (1 - blinkAmount * 0.85) + blinkAmount * 0.34;
    if (Math.abs(topLidPitch) > 1e-4 || wConfused > 0.01) {
      for (const lid of this.eyelidTopBones) {
        const asym = wConfused > 0.01 ? (lid.sideSign > 0 ? -wConfused * 0.038 : wConfused * 0.042) : 0;
        const angle = topLidPitch + asym;
        if (Math.abs(angle) > 1e-4) {
          this.applyWorldDeltaToBone(lid, null, _faceRight, angle);
        }
      }
    }

    // Eyebrows: clear, readable anime arcs with zero extreme distortion
    const baseBrowY =
      (wSurprised * 0.052 +
        wExcited * 0.034 +
        wHappy * 0.020 +
        wShy * 0.012 -
        wAngry * 0.034 -
        wSad * 0.020) *
      unit;
    if (
      Math.abs(baseBrowY) > 1e-5 ||
      wSad > 0.01 ||
      wAngry > 0.01 ||
      wShy > 0.01 ||
      wConfused > 0.01
    ) {
      for (const brow of this.eyebrowBones) {
        const lowerName = brow.bone.name.toLowerCase();
        const isInner = /01/.test(lowerName);
        const isOuter = /03/.test(lowerName);
        const innerOffset = isInner
          ? (wShy * 0.018 + wSad * 0.032 - wAngry * 0.024) * unit
          : isOuter
          ? -wSad * 0.016 * unit
          : 0;
        const confusedOffset = brow.sideSign * wConfused * 0.036 * unit;
        _vec3C.copy(_faceUp).multiplyScalar(baseBrowY + innerOffset + confusedOffset);

        const symRoll = brow.sideSign * (wAngry * 0.154 - wSad * 0.133 - wShy * 0.073);
        const asymRoll = wConfused * 0.087;
        this.applyWorldDeltaToBone(brow, _vec3C, _faceForward, symRoll + asymRoll);
      }
    }

    // Lip corners: cute anime smiles, subtle soft sadness, slight narrowed corners on Surprised "o"
    const smileLift =
      (wHappy * 0.024 + wExcited * 0.026 + wShy * 0.015 - wSad * 0.022 - wAngry * 0.016) * unit;
    const smileWide =
      (wHappy * 0.015 + wExcited * 0.016 + wShy * 0.008 - wSurprised * 0.014) * unit;
    if (Math.abs(smileLift) > 1e-5 || Math.abs(smileWide) > 1e-5 || wConfused > 0.01) {
      for (const corner of this.lipSmileBones) {
        const asymConfused = corner.sideSign * wConfused * 0.012 * unit;
        _vec3C
          .copy(_faceUp)
          .multiplyScalar(smileLift + asymConfused)
          .addScaledVector(_faceRight, corner.sideSign * smileWide);
        this.applyWorldDeltaToBone(corner, _vec3C, null, 0);
      }
    }

    // Head posture: apply pitch, yaw, and roll all on head.x so head/face/hair/hat move rigidly together
    // (In this rig head.x is NOT a child of neck.x; rotating neck.x independently tears lower jaw/dress vertices.)
    let headPitch =
      -wHappy * 0.018 -
      wExcited * 0.028 -
      wSurprised * 0.032 +
      wSad * 0.048 +
      wAngry * 0.028 +
      wShy * 0.046;
    let headYaw = wShy * 0.055 - wAngry * 0.024 + wConfused * 0.032;
    let headRoll = wHappy * 0.040 + wExcited * 0.032 - wShy * 0.040 + wConfused * 0.095;

    if (this.isSpeaking) {
      headPitch += Math.sin(elapsed * 4.0) * 0.018 * this.smoothedLipLevel;
      headYaw += Math.sin(elapsed * 1.9) * 0.014;
    }

    if (this.headBoneState) {
      if (Math.abs(headPitch) > 1e-4) {
        this.applyWorldDeltaToBone(this.headBoneState, null, _faceRight, headPitch);
      }
      if (Math.abs(headYaw) > 1e-4) {
        this.applyWorldDeltaToBone(this.headBoneState, null, _worldUp, headYaw * 0.65);
      }
      if (Math.abs(headRoll) > 1e-4) {
        this.applyWorldDeltaToBone(this.headBoneState, null, _faceForward, headRoll * 0.72);
      }
    }

    // Dynamic mood-based environment, studio lighting & particles in the existing single 3D scene
    this.updateMoodEnvironment(delta);

    if (this.proceduralCoreMat) {
      this.proceduralCoreMat.emissiveIntensity = this.isSpeaking
        ? 1.1 + this.smoothedLipLevel * 1.6
        : 0.9;
    }
  }

  private initMoodParticles(): void {
    const count = 84;
    const positions = new Float32Array(count * 3);
    this.particlePhases = new Float32Array(count);
    for (let i = 0; i < count; i++) {
      positions[i * 3] = (Math.random() - 0.5) * 4.4;
      positions[i * 3 + 1] = Math.random() * 2.8 + 0.1;
      positions[i * 3 + 2] = (Math.random() - 0.5) * 3.6 - 0.4;
      this.particlePhases[i] = Math.random() * Math.PI * 2;
    }
    const geo = new THREE.BufferGeometry();
    geo.setAttribute("position", new THREE.BufferAttribute(positions, 3));
    this.particleTexture = createParticleGlowTexture();
    this.particleMaterial = new THREE.PointsMaterial({
      map: this.particleTexture,
      color: 0xcbd5e1,
      size: 0.055,
      transparent: true,
      opacity: 0.16,
      depthWrite: false,
      blending: THREE.AdditiveBlending,
    });
    this.particlePoints = new THREE.Points(geo, this.particleMaterial);
    this.particlePoints.visible = false;
    this.scene.add(this.particlePoints);
  }

  private updateMoodEnvironment(delta: number): void {
    const cfg = MOOD_ATMOSPHERE[this.activeMood] ?? MOOD_ATMOSPHERE.normal;
    const rate = Math.min(1, delta * 3.2);

    if (this.chatStageMode || this.activeMood !== "normal") {
      if (this.scene.background instanceof THREE.Color) {
        _tmpColor.setHex(cfg.bg);
        this.scene.background.lerp(_tmpColor, rate);
      }
      if (this.scene.fog instanceof THREE.FogExp2) {
        _tmpColor.setHex(cfg.bg);
        this.scene.fog.color.lerp(_tmpColor, rate);
        this.scene.fog.density = THREE.MathUtils.damp(this.scene.fog.density, cfg.fogDensity, 3.0, delta);
      }
    }

    _tmpColor.setHex(cfg.hemiSky);
    this.hemiLight.color.lerp(_tmpColor, rate);
    _tmpColor.setHex(cfg.hemiGround);
    this.hemiLight.groundColor.lerp(_tmpColor, rate);
    this.hemiLight.intensity = THREE.MathUtils.damp(this.hemiLight.intensity, cfg.hemiIntensity, 3.2, delta);

    _tmpColor.setHex(cfg.keyColor);
    this.keyLight.color.lerp(_tmpColor, rate);
    this.keyLight.intensity = THREE.MathUtils.damp(this.keyLight.intensity, cfg.keyIntensity, 3.2, delta);

    _tmpColor.setHex(cfg.rimColor);
    this.rimLight.color.lerp(_tmpColor, rate);
    this.rimLight.intensity = THREE.MathUtils.damp(this.rimLight.intensity, cfg.rimIntensity, 3.2, delta);

    if (this.particlePoints && this.particleMaterial) {
      this.particlePoints.visible = !this.isSoftwareGl && (this.chatStageMode || this.activeMood !== "normal");
      if (this.particlePoints.visible) {
        _tmpColor.setHex(cfg.particleColor);
        this.particleMaterial.color.lerp(_tmpColor, rate);
        this.particleMaterial.opacity = THREE.MathUtils.damp(
          this.particleMaterial.opacity,
          cfg.particleOpacity,
          3.0,
          delta
        );
        this.particleMaterial.size = THREE.MathUtils.damp(
          this.particleMaterial.size,
          cfg.particleScale,
          3.0,
          delta
        );

        const posAttr = this.particlePoints.geometry.getAttribute("position") as THREE.BufferAttribute;
        const arr = posAttr.array as Float32Array;
        const elapsed = this.clock.elapsedTime;
        const isRain = this.activeMood === "sad";
        for (let i = 0; i < this.particlePhases.length; i++) {
          const idx = i * 3;
          arr[idx + 1] += cfg.particleVelY * delta;
          if (!isRain) {
            arr[idx] += Math.sin(elapsed * 0.65 + this.particlePhases[i]) * 0.04 * delta;
          }
          if (arr[idx + 1] > 2.9) arr[idx + 1] = 0.05;
          if (arr[idx + 1] < 0.05) arr[idx + 1] = 2.85;
        }
        posAttr.needsUpdate = true;
      }
    }
  }

  private advanceFrame(delta: number): void {
    this.revertAllFacialBones();

    if (this.isProceduralDefault && this.isAnimPlaying) {
      const speedMul = this.isSpeaking ? 1.85 : 1;
      if (this.proceduralOuterRing) {
        this.proceduralOuterRing.rotation.y += delta * 0.48 * this.animSpeed * speedMul;
        this.proceduralOuterRing.rotation.x = Math.sin(this.clock.elapsedTime * 0.7) * 0.25;
      }
      if (this.proceduralInnerRing) {
        this.proceduralInnerRing.rotation.x += delta * 0.65 * this.animSpeed * speedMul;
        this.proceduralInnerRing.rotation.z += delta * 0.3 * this.animSpeed * speedMul;
      }
      if (this.proceduralCore) {
        this.proceduralCore.rotation.y -= delta * 0.8 * this.animSpeed * speedMul;
      }
    }

    if (this.mixer && this.isAnimPlaying) {
      this.mixer.update(delta);
      if (this.boxHelper && this.showBounds) {
        this.boxHelper.update();
      }
      const now = performance.now();
      if (this.activeAction && now - this.lastAnimEmit > 60) {
        this.lastAnimEmit = now;
        const clip = this.clips[this.activeClipIndex];
        this.callbacks.onAnimationTick?.(
          this.activeAction.time,
          clip ? clip.duration : 0
        );
      }
    }

    this.updateFaceAndSpeech(delta);

    // Smooth camera zoom-in when speaking/expressing vs subtle waist-up zoom-out when calm
    const zoomTarget =
      this.isSpeaking || this.activeExpression !== "neutral" || this.activeMood === "romantic"
        ? 1
        : 0;
    this.chatZoomBlend = THREE.MathUtils.damp(this.chatZoomBlend, zoomTarget, 2.8, delta);

    // Live Auto-Focus: keeps waist-up/face composition locked cleanly in Chat & Portrait mode
    if (this.autoFocusEnabled && !this.isProceduralDefault) {
      if (this.chatStageMode) {
        this.computeChatCameraPose(_vec3A, _vec3B);
      } else {
        this.computeFaceCameraPose(_vec3A, _vec3B);
      }
      const lambda = this.chatStageMode ? 4.2 : 10;
      this.controls.target.x = THREE.MathUtils.damp(this.controls.target.x, _vec3B.x, lambda, delta);
      this.controls.target.y = THREE.MathUtils.damp(this.controls.target.y, _vec3B.y, lambda, delta);
      this.controls.target.z = THREE.MathUtils.damp(this.controls.target.z, _vec3B.z, lambda, delta);

      if (this.chatStageMode || this.cameraTransition.active) {
        this.camera.position.x = THREE.MathUtils.damp(this.camera.position.x, _vec3A.x, lambda, delta);
        this.camera.position.y = THREE.MathUtils.damp(this.camera.position.y, _vec3A.y, lambda, delta);
        this.camera.position.z = THREE.MathUtils.damp(this.camera.position.z, _vec3A.z, lambda, delta);
        if (this.camera.position.distanceTo(_vec3A) < 0.012) {
          this.cameraTransition.active = false;
        }
      }
    } else if (this.cameraTransition.active) {
      const lambda = 9;
      this.camera.position.x = THREE.MathUtils.damp(
        this.camera.position.x,
        this.cameraTransition.targetPos.x,
        lambda,
        delta
      );
      this.camera.position.y = THREE.MathUtils.damp(
        this.camera.position.y,
        this.cameraTransition.targetPos.y,
        lambda,
        delta
      );
      this.camera.position.z = THREE.MathUtils.damp(
        this.camera.position.z,
        this.cameraTransition.targetPos.z,
        lambda,
        delta
      );
      this.controls.target.x = THREE.MathUtils.damp(
        this.controls.target.x,
        this.cameraTransition.targetLook.x,
        lambda,
        delta
      );
      this.controls.target.y = THREE.MathUtils.damp(
        this.controls.target.y,
        this.cameraTransition.targetLook.y,
        lambda,
        delta
      );
      this.controls.target.z = THREE.MathUtils.damp(
        this.controls.target.z,
        this.cameraTransition.targetLook.z,
        lambda,
        delta
      );

      if (
        this.camera.position.distanceTo(this.cameraTransition.targetPos) < 0.015 &&
        this.controls.target.distanceTo(this.cameraTransition.targetLook) < 0.015
      ) {
        this.camera.position.copy(this.cameraTransition.targetPos);
        this.controls.target.copy(this.cameraTransition.targetLook);
        this.cameraTransition.active = false;
      }
    }

    this.controls.update();
  }

  private tick = (): void => {
    if (this.disposed) return;
    const delta = Math.min(this.clock.getDelta(), 0.1);
    this.advanceFrame(delta);
    this.renderer.render(this.scene, this.camera);

    if (this.needsContinuousLoop()) {
      if (this.isSoftwareGl) {
        this.afterDraw(this.tick);
      } else {
        this.frameId = requestAnimationFrame(this.tick);
      }
    } else {
      this.frameId = 0;
    }
  };

  public requestRender(): void {
    if (this.disposed) return;
    if (this.needsContinuousLoop()) return;
    if (this.renderBusy) {
      this.renderDirty = true;
      return;
    }
    this.renderBusy = true;
    this.frameId = requestAnimationFrame(() => {
      if (this.disposed) return;
      this.renderDirty = false;
      this.controls.update();
      this.renderer.render(this.scene, this.camera);
      const done = () => {
        this.renderBusy = false;
        if (this.renderDirty) this.requestRender();
      };
      if (this.isSoftwareGl) this.afterDraw(done);
      else done();
    });
  }

  public dispose(): void {
    this.disposed = true;
    this.stopLoop();
    this.resizeObserver.disconnect();
    this.renderer.domElement.removeEventListener("webglcontextlost", this.handleContextLost);
    this.renderer.domElement.removeEventListener(
      "webglcontextrestored",
      this.handleContextRestored
    );
    this.clearCurrentSubject();
    this.clayMaterial.dispose();
    this.wireframeMaterial.dispose();
    this.normalsMaterial.dispose();
    this.contactTexture.dispose();
    this.contactPlane.geometry.dispose();
    (this.contactPlane.material as THREE.Material).dispose();
    if (this.gridHelper) {
      this.gridHelper.geometry.dispose();
      const mat = this.gridHelper.material;
      if (Array.isArray(mat)) mat.forEach((m) => m.dispose());
      else mat.dispose();
    }
    this.envTexture.dispose();
    if (this.particlePoints) {
      this.particlePoints.geometry.dispose();
      this.scene.remove(this.particlePoints);
    }
    this.particleMaterial?.dispose();
    this.particleTexture?.dispose();
    this.dracoLoader.dispose();
    this.controls.dispose();
    this.renderer.dispose();
    if (this.renderer.domElement.parentElement === this.container) {
      this.container.removeChild(this.renderer.domElement);
    }
  }
}
