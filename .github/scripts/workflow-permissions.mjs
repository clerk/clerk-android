import fs from 'node:fs';
import path from 'node:path';

const indentOf = line => line.length - line.trimStart().length;
const isContent = line => line.trim() !== '' && !line.trim().startsWith('#');
const keyOf = line => /^\s*([\w-]+):/.exec(line)?.[1];
const valueOf = line => line.slice(line.indexOf(':') + 1).replace(/\s#.*$/, '').trim();

const inlineEntries = value =>
  value
    .replace(/^\{|\}$/g, '')
    .split(',')
    .map(entry => entry.split(':').map(part => part.trim()))
    .filter(([permission, level]) => permission && level);

function jobAt(lines, index) {
  for (let at = index; at >= 0; at--) {
    if (!isContent(lines[at])) continue;
    if (indentOf(lines[at]) === 0) return undefined;
    if (indentOf(lines[at]) === 2 && keyOf(lines[at])) {
      for (let up = at - 1; up >= 0; up--) {
        if (isContent(lines[up]) && indentOf(lines[up]) === 0) {
          return keyOf(lines[up]) === 'jobs' ? keyOf(lines[at]) : undefined;
        }
      }
    }
  }
  return undefined;
}

export function writeGrants(text) {
  const lines = text.split('\n');
  const grants = [];
  const scopeOf = index => jobAt(lines, index) ?? 'workflow';
  lines.forEach((line, index) => {
    if (!isContent(line)) return;
    const key = keyOf(line);
    if (key === 'permissions') {
      const value = valueOf(line);
      if (value === 'write-all') grants.push({ job: scopeOf(index), permission: 'write-all' });
      if (value.startsWith('{')) {
        for (const [permission, level] of inlineEntries(value)) {
          if (level === 'write') grants.push({ job: scopeOf(index), permission });
        }
      }
      if (value !== '') return;
      const indent = indentOf(line);
      for (let child = index + 1; child < lines.length; child++) {
        if (!isContent(lines[child])) continue;
        if (indentOf(lines[child]) <= indent) break;
        if (valueOf(lines[child]) === 'write') {
          grants.push({ job: scopeOf(index), permission: keyOf(lines[child]) });
        }
      }
    } else if (key?.startsWith('permission-') && valueOf(line) === 'write') {
      grants.push({ job: scopeOf(index), permission: `app:${key.slice('permission-'.length)}` });
    }
  });
  return grants;
}

export function hasTopLevelPermissions(text) {
  return text.split('\n').some(line => /^permissions:/.test(line));
}

export function checksOutPullRequestCode(text) {
  if (!/^\s*pull_request_target:/m.test(text) && !/^on:\s*\[?.*pull_request_target/m.test(text)) {
    return false;
  }
  return /github\.event\.pull_request\.head\.(sha|ref|repo)|github\.head_ref|refs\/pull\//.test(text);
}

export function readWorkflows(directory) {
  return fs
    .readdirSync(directory)
    .filter(file => /\.ya?ml$/.test(file))
    .sort()
    .map(file => ({ file, text: fs.readFileSync(path.join(directory, file), 'utf8') }));
}
