// Reproducible shared devotional resources. Does not download or rewrite corpus texts.
import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import {Converter} from 'opencc-js';
const root = path.resolve(import.meta.dirname, '..');
const traditional = Converter({from: 'cn', to: 'tw'});
const source = fs.readFileSync(path.join(root, 'data/devotions.json'));
const data = JSON.parse(source);
function localize(value) {
  if (Array.isArray(value)) return value.map(localize);
  if (value && typeof value === 'object') {
    if (value.en && value.zhHans) return {...value, zhHant: value.zhHant ?? traditional(value.zhHans)};
    return Object.fromEntries(Object.entries(value).map(([key, child]) => [key, localize(child)]));
  }
  return value;
}
const prayers = new Set(data.prayers.map(p => p.id));
assert.equal(prayers.size, 12);
assert.equal(data.sets.length, 4);
assert.deepEqual(data.sets.flatMap(s => s.days).sort(), [1,2,3,4,5,6,7]);
for (const id of [...data.opening, ...data.closing, 'our_father', 'hail_mary', 'glory_be', 'fatima']) assert(prayers.has(id), id);
const assets = path.join(root, 'app/src/main/assets');
const bibleKeys = new Set(fs.readFileSync(path.join(assets, 'bibles/cuvs.tsv'), 'utf8')
  .split('\n').filter(line => line && !line.startsWith('#')).map(line => line.split('\t', 3).join(':')));
const bridgeSource = fs.readFileSync(path.join(root, 'app/src/main/java/org/yanjing/app/core/CuvVerseBridges.kt'), 'utf8');
const bridges = new Map([...bridgeSource.matchAll(/VerseKey\((\d+),(\d+),(\d+)\) to VerseKey\((\d+),(\d+),(\d+)\)/g)]
  .map(match => [match.slice(1, 4).join(':'), match.slice(4, 7).join(':')]));
for (const set of data.sets) {
  assert.equal(set.mysteries.length, 5, set.id);
  for (const mystery of set.mysteries) {
    const {book, chapter, start, end} = mystery.passage;
    assert([book, chapter, start, end].every(Number.isSafeInteger) &&
      book >= 1 && book <= 66 && chapter >= 1 && start >= 1 && end >= start && end <= 176, mystery.reference.en);
    for (let verse = start; verse <= end; verse++) {
      const key = `${book}:${chapter}:${verse}`;
      assert(bibleKeys.has(key) || bibleKeys.has(bridges.get(key)), key);
    }
  }
}
const sha = bytes => crypto.createHash('sha256').update(bytes).digest('hex');
const catalog = JSON.stringify(localize(data), null, 2) + '\n';
const manifest = JSON.stringify({schema: 1, source: 'data/devotions.json', sourceSha256: sha(source),
  catalogSha256: sha(catalog), prayers: prayers.size, sets: data.sets.length, mysteries: 20, languages: ['en', 'zhHans', 'zhHant']}, null, 2) + '\n';
for (const target of [assets, path.join(root, 'ios/YanJing/Resources/Corpus')]) {
  const output = path.join(target, 'devotions');
  fs.mkdirSync(output, {recursive: true});
  fs.writeFileSync(path.join(output, 'catalog.json'), catalog);
  fs.writeFileSync(path.join(output, 'manifest.json'), manifest);
}
fs.copyFileSync(path.join(root, 'third_party/DEVOTIONS-NOTICE.txt'), path.join(assets, 'DEVOTIONS-NOTICE.txt'));
console.log('Devotions ready: 12 prayers, 4 sets, 20 mysteries, three languages.');
