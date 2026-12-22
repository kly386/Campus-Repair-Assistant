//定义需要加密的路径前缀
const IV_LENGTH = 12;
//受保护的路径
const PROTECTED_PREFIXES = ['/auth/', '/orders', '/evaluations', '/admin/users'];

//读取.env文件中的VITE_PARAM_CRYPTO_KEY变量，作为加密密钥
function configuredKey() {
  return (import.meta.env?.VITE_PARAM_CRYPTO_KEY || '').trim();
}

function toBase64(bytes) {
  let binary = '';
  for (let i = 0; i < bytes.length; i += 0x8000) {
    binary += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
  }
  return btoa(binary);
}

async function deriveKeys(keyMaterial) {
  const material = new TextEncoder().encode(keyMaterial);
  const digest = await crypto.subtle.digest('SHA-256', material);
  const [aesKey, hmacKey] = await Promise.all([
    crypto.subtle.importKey('raw', digest, { name: 'AES-GCM' }, false, ['encrypt']),
    crypto.subtle.importKey('raw', digest, { name: 'HMAC', hash: 'SHA-256' }, false, ['sign'])
  ]);
  return { aesKey, hmacKey };
}

function randomNonce() {
  if (globalThis.crypto?.randomUUID) {
    return crypto.randomUUID();
  }
  const bytes = new Uint8Array(16);
  crypto.getRandomValues(bytes);
  return Array.from(bytes, (byte) => byte.toString(16).padStart(2, '0')).join('');
}

/** 生成与后端 ParamCryptoService 兼容的 AES-256-GCM + HMAC-SHA256 加密信封。 */
export async function encryptEnvelope(plainText, keyMaterial = configuredKey()) {
  if (!keyMaterial) {
    throw new Error('未配置 VITE_PARAM_CRYPTO_KEY');
  }
  const { aesKey, hmacKey } = await deriveKeys(keyMaterial);
  const iv = crypto.getRandomValues(new Uint8Array(IV_LENGTH));
  const encrypted = new Uint8Array(await crypto.subtle.encrypt(
    { name: 'AES-GCM', iv, tagLength: 128 },
    aesKey,
    new TextEncoder().encode(plainText)
  ));
  const cipherText = toBase64(encrypted);
  const ivText = toBase64(iv);
  const timestamp = Date.now();
  const nonce = randomNonce();
  const payload = `${cipherText}.${ivText}.${timestamp}.${nonce}`;
  const signature = await crypto.subtle.sign('HMAC', hmacKey, new TextEncoder().encode(payload));
  return {
    cipherText,
    iv: ivText,
    timestamp,
    nonce,
    sign: toBase64(new Uint8Array(signature))
  };
}

export function isProtectedPath(url = '') {
  const path = url.split('?')[0];
  return PROTECTED_PREFIXES.some((prefix) => path === prefix.replace(/\/$/, '')
    || path.startsWith(prefix));
}

function isJsonBody(data, headers) {
  if (data === undefined || data === null) {
    return false;
  }
  if (typeof FormData !== 'undefined' && data instanceof FormData) {
    return false;
  }
  if (typeof Blob !== 'undefined' && data instanceof Blob) {
    return false;
  }
  if (data instanceof ArrayBuffer || ArrayBuffer.isView(data)) {
    return false;
  }
  if (typeof URLSearchParams !== 'undefined' && data instanceof URLSearchParams) {
    return false;
  }
  const contentType = headers?.['Content-Type'] || headers?.['content-type'];
  return !contentType || String(contentType).toLowerCase().includes('application/json');
}

function isEnvelope(data) {
  return Boolean(data && typeof data === 'object'
    && data.cipherText && data.iv && data.timestamp && data.nonce && data.sign);
}

/** Axios 请求拦截器：仅在配置了密钥且命中 @DecryptRequestBody 接口时发送加密信封。 */
export async function encryptRequestBody(config) {
  const method = String(config.method || 'get').toLowerCase();
  if (!['post', 'put', 'patch', 'delete'].includes(method)
      || !isProtectedPath(config.url)
      || config._paramEncrypted
      || isEnvelope(config.data)
      || !isJsonBody(config.data, config.headers)) {
    return config;
  }
  const key = configuredKey();
  if (!key) {
    return config;
  }
  const plain = typeof config.data === 'string' ? config.data : JSON.stringify(config.data);
  config.data = await encryptEnvelope(plain, key);
  config.headers = config.headers || {};
  config.headers['Content-Type'] = 'application/json';
  config._paramEncrypted = true;
  return config;
}

export default encryptRequestBody;
