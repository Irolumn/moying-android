import { execSync } from 'node:child_process';
import crypto from 'node:crypto';
import fs from 'node:fs';

function parseArgs(argv) {
  const args = {};
  for (let i = 0; i < argv.length; i += 1) {
    const key = argv[i];
    if (!key.startsWith('--')) continue;
    const name = key.slice(2);
    const next = argv[i + 1];
    if (!next || next.startsWith('--')) {
      args[name] = true;
    } else {
      args[name] = next;
      i += 1;
    }
  }
  return args;
}

function getToken() {
  if (process.env.GITHUB_TOKEN) return process.env.GITHUB_TOKEN.trim();
  const out = execSync('git credential fill', {
    input: 'protocol=https\nhost=github.com\n\n',
    encoding: 'utf8',
    stdio: ['pipe', 'pipe', 'ignore'],
  });
  const line = out.split(/\r?\n/).find((l) => l.startsWith('password='));
  if (!line) throw new Error('No GitHub token found in git credential store or GITHUB_TOKEN');
  return line.slice('password='.length).trim();
}

const args = parseArgs(process.argv.slice(2));
const owner = args.owner || 'Irolumn';
const repo = args.repo || 'moying-android';
const tag = args.tag;
const commit = args.commit;
const apkPath = args.apk || 'app/build/outputs/apk/release/app-release.apk';
const assetName = args.asset;
const versionCode = args['version-code'] || '';
const notesPath = args.notes || '';
const title = args.title || `墨映 ${tag}`;

if (!tag || !commit || !assetName) {
  throw new Error('Usage: node scripts/github-release.mjs --tag vX.Y.Z --commit <sha> --asset moying-X.Y.Z.apk [--version-code N] [--notes path]');
}

const token = getToken();
const apiHeaders = {
  Authorization: `Bearer ${token}`,
  Accept: 'application/vnd.github+json',
  'X-GitHub-Api-Version': '2022-11-28',
  'User-Agent': 'moying-release-bot',
};

const apkBytes = fs.readFileSync(apkPath);
const localSize = apkBytes.length;
const localSha = crypto.createHash('sha256').update(apkBytes).digest('hex');

let notes = notesPath && fs.existsSync(notesPath)
  ? fs.readFileSync(notesPath, 'utf8')
  : `## 墨映 ${tag}\n`;
notes = notes
  .replaceAll('{{APK_SHA256}}', localSha)
  .replaceAll('{{APK_SIZE}}', String(localSize))
  .replaceAll('{{VERSION_CODE}}', String(versionCode))
  .replaceAll('{{COMMIT}}', commit);

if (!notes.includes(localSha)) {
  notes = `${notes.trimEnd()}\n\n### 构建校验\n- \`versionCode\`: \`${versionCode}\`\n- 提交: \`${commit}\`\n- 附件: \`${assetName}\` (${localSize.toLocaleString('en-US')} bytes)\n- SHA-256: \`${localSha}\`\n`;
}

console.log(`Local APK: ${localSize} bytes, SHA-256=${localSha}`);

const listRes = await fetch(`https://api.github.com/repos/${owner}/${repo}/releases?per_page=30`, { headers: apiHeaders });
if (!listRes.ok) throw new Error(`List releases failed: ${listRes.status}`);
const releases = await listRes.json();
let release = releases.find((r) => r.tag_name === tag);

if (!release) {
  const createRes = await fetch(`https://api.github.com/repos/${owner}/${repo}/releases`, {
    method: 'POST',
    headers: { ...apiHeaders, 'Content-Type': 'application/json' },
    body: JSON.stringify({
      tag_name: tag,
      target_commitish: commit,
      name: title,
      body: notes,
      draft: true,
      prerelease: false,
    }),
  });
  if (!createRes.ok) throw new Error(`Create draft failed: ${createRes.status} ${await createRes.text()}`);
  release = await createRes.json();
  console.log(`Created draft release id=${release.id}`);
} else if (!release.draft) {
  throw new Error(`Release ${tag} is already published! Use a new version for subsequent changes.`);
} else {
  console.log(`Reusing existing draft release id=${release.id}`);
}

for (const existing of release.assets || []) {
  if (existing.name === assetName) {
    const delRes = await fetch(`https://api.github.com/repos/${owner}/${repo}/releases/assets/${existing.id}`, {
      method: 'DELETE',
      headers: apiHeaders,
    });
    if (!delRes.ok) throw new Error(`Delete prior draft asset failed: ${delRes.status}`);
  }
}

const uploadUrl = `https://uploads.github.com/repos/${owner}/${repo}/releases/${release.id}/assets?name=${encodeURIComponent(assetName)}`;
const uploadRes = await fetch(uploadUrl, {
  method: 'POST',
  headers: {
    ...apiHeaders,
    'Content-Type': 'application/vnd.android.package-archive',
    'Content-Length': String(localSize),
  },
  body: apkBytes,
});
if (!uploadRes.ok) throw new Error(`Upload APK failed: ${uploadRes.status} ${await uploadRes.text()}`);
const asset = await uploadRes.json();
console.log(`Uploaded draft asset: id=${asset.id}, name=${asset.name}, size=${asset.size}`);
if (asset.name !== assetName || asset.size !== localSize) {
  throw new Error(`Asset metadata mismatch: name=${asset.name}, size=${asset.size} vs ${localSize}`);
}

const dlRes = await fetch(`https://api.github.com/repos/${owner}/${repo}/releases/assets/${asset.id}`, {
  headers: {
    Authorization: `Bearer ${token}`,
    Accept: 'application/octet-stream',
    'X-GitHub-Api-Version': '2022-11-28',
    'User-Agent': 'moying-release-bot',
  },
});
if (!dlRes.ok) throw new Error(`Draft download verification failed: ${dlRes.status}`);
const downloaded = Buffer.from(await dlRes.arrayBuffer());
const dlSha = crypto.createHash('sha256').update(downloaded).digest('hex');
console.log(`Draft round-trip: size=${downloaded.length}, SHA-256=${dlSha}`);
if (downloaded.length !== localSize || dlSha !== localSha) {
  throw new Error(`Draft round-trip mismatch! size=${downloaded.length} vs ${localSize}, sha=${dlSha} vs ${localSha}`);
}

const pubRes = await fetch(`https://api.github.com/repos/${owner}/${repo}/releases/${release.id}`, {
  method: 'PATCH',
  headers: { ...apiHeaders, 'Content-Type': 'application/json' },
  body: JSON.stringify({ draft: false, name: title, body: notes }),
});
if (!pubRes.ok) throw new Error(`Publish release failed: ${pubRes.status} ${await pubRes.text()}`);
const live = await pubRes.json();
console.log(`Published release: ${live.html_url} (draft=${live.draft}, tag=${live.tag_name})`);

const tagRes = await fetch(`https://api.github.com/repos/${owner}/${repo}/releases/tags/${tag}`, { headers: apiHeaders });
if (!tagRes.ok) throw new Error(`Release tag check failed: ${tagRes.status}`);
const liveTag = await tagRes.json();
const liveAsset = (liveTag.assets || []).find((a) => a.name === assetName);
if (!liveAsset || liveTag.draft) throw new Error('Public release asset missing or still draft!');

const pageHead = await fetch(liveTag.html_url, { method: 'HEAD', redirect: 'follow' });
const headRes = await fetch(liveAsset.browser_download_url, { method: 'HEAD', redirect: 'follow' });
console.log(`Public release page HEAD: ${pageHead.status}`);
console.log(`Live public APK HEAD: status=${headRes.status}, content-length=${headRes.headers.get('content-length')}, url=${liveAsset.browser_download_url}`);
if (pageHead.status !== 200 || headRes.status !== 200 || Number(headRes.headers.get('content-length')) !== localSize) {
  throw new Error(`Public verification failed: page=${pageHead.status}, apk=${headRes.status}, len=${headRes.headers.get('content-length')}`);
}
console.log('ALL RELEASE VERIFICATIONS PASSED!');
