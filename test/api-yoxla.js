// Lists framework methods used by a classes.dex that are newer than its minSdk, so that each one can be
// checked for a version test in the code.  node test/api-yoxla.js <classes.dex> <minSdk>
const { execFileSync } = require('child_process');
const fs = require('fs');
const [dex, min] = [process.argv[2], Number(process.argv[3])];
const sdk = 'D:/Android/sdk';

const xml = fs.readFileSync(sdk + '/platforms/android-35/data/api-versions.xml', 'utf8');
const classes = new Map();
let current = null;
for (const line of xml.split('\n')) {
  let m;
  if ((m = line.match(/<class name="([^"]+)"(?:[^>]*? since="([\d.]+)")?/))) {
    current = { since: Number(m[2] || 1), members: new Map(), parents: [] };
    classes.set(m[1], current);
  } else if (current && (m = line.match(/<(?:extends|implements) name="([^"]+)"/))) {
    current.parents.push(m[1]);
  } else if (current && (m = line.match(/<(?:method|field) name="([^"]+)"(?:[^>]*? since="([\d.]+)")?/))) {
    current.members.set(m[1].replace(/&lt;/g, '<').replace(/&gt;/g, '>'), Number(m[2] || current.since));
  }
}

function since(cls, member) {
  const c = classes.get(cls);
  if (!c) return null;
  if (c.members.has(member)) return Math.max(c.since, c.members.get(member));
  let best = null;
  for (const p of c.parents) {
    const s = since(p, member);
    if (s !== null && (best === null || s < best)) best = s;
  }
  return best;
}

const dump = execFileSync(sdk + '/build-tools/35.0.1/dexdump.exe', ['-d', dex], { maxBuffer: 1 << 28 }).toString();
const found = new Map();
let where = '';
for (const line of dump.split('\n')) {
  let m;
  if ((m = line.match(/^\s*Class descriptor\s*: 'L([^;]+);'/))) where = m[1].split('/').pop();
  else if ((m = line.match(/(?:invoke-[\w\/-]+|[si](?:get|put)[\w-]*) .*?L([\w\/$]+);\.([\w<>$]+):(\([^ ]*|)/))) {
    const s = since(m[1], m[3] ? m[2] + m[3] : m[2]);
    if (s !== null && s > min) {
      const key = `${s}  ${m[1]}.${m[2]}`;
      if (!found.has(key)) found.set(key, new Set());
      found.get(key).add(where);
    }
  }
}
for (const [k, v] of [...found].sort((a, b) => parseFloat(a[0]) - parseFloat(b[0]))) console.log(k, ' <- ', [...v].join(', '));
console.log(`${found.size} ad, minSdk ${min}`);
