// Run after building and signing the APK. The Release must be marked latest.
import fs from 'node:fs';
import crypto from 'node:crypto';
import path from 'node:path';
import {gzipSync} from 'node:zlib';
const root=path.resolve(import.meta.dirname,'..');
const gradle=fs.readFileSync(path.join(root,'app/build.gradle.kts'),'utf8');
const versionName=gradle.match(/versionName\s*=\s*"([0-9.]+)"/)[1];
const versionCode=Number(gradle.match(/versionCode\s*=\s*(\d+)/)[1]);
const apkName=`yanjing-${versionName}.apk`;
const apk=path.join(root,'dist',apkName);
const bytes=fs.readFileSync(apk);
const sha256=crypto.createHash('sha256').update(bytes).digest('hex');
const metadata={schema:1,applicationId:'org.yanjing.app',versionCode,versionName,minSdk:26,
  apkUrl:`https://github.com/KiRenk0/yanjing-bible/releases/download/v${versionName}/${apkName}`,
  size:bytes.length,sha256,
  notes:'新增全部经典跨库句意检索、相近经文（同经典／跨经典）、收藏个人笔记与标签筛选、跨端离线 JSON 备份合并与 Markdown 笔记导出、阅读对照译本及玫瑰经经文预览。提供 Android APK 与 iOS 未签名 IPA，Android 保持原签名可覆盖升级。',
  notesLocalized:{
    en:'Adds All Texts semantic search, Related Passages (same or across texts), personal notes and tags with filtering, cross-platform offline JSON backup merge and Markdown study notes export, parallel translation reading and Rosary scripture previews. APK and unsigned iOS IPA included. Android keeps its existing signing certificate.',
    'zh-CN':'新增全部经典跨库句意检索、相近经文（同经典／跨经典）、收藏个人笔记与标签筛选、跨端离线 JSON 备份合并与 Markdown 笔记导出、阅读对照译本及玫瑰经经文预览。提供 Android APK 与 iOS 未签名 IPA，Android 保持原签名可覆盖升级。',
    'zh-TW':'新增全部經典跨庫句意檢索、相近經文（同經典／跨經典）、收藏個人筆記與標籤篩選、跨端離線 JSON 備份合併與 Markdown 筆記匯出、閱讀對照譯本及玫瑰經經文預覽。提供 Android APK 與 iOS 未簽名 IPA，Android 保持原簽名可覆蓋升級。'
  }};
const armName=`yanjing-${versionName}-arm64-v8a.apk`;
const armBytes=fs.readFileSync(path.join(root,'dist',armName));
metadata.arm64={apkUrl:`https://github.com/KiRenk0/yanjing-bible/releases/download/v${versionName}/${armName}`,size:armBytes.length,
  sha256:crypto.createHash('sha256').update(armBytes).digest('hex')};
fs.writeFileSync(path.join(root,'dist/update.json'),JSON.stringify(metadata,null,2)+'\n');
fs.writeFileSync(path.join(root,'dist/SHA256SUMS.txt'),`${sha256}  ${apkName}\n${metadata.arm64.sha256}  ${armName}\n`);
const mapping=fs.readFileSync(path.join(root,'app/build/outputs/mapping/release/mapping.txt'));
fs.writeFileSync(path.join(root,'dist',`yanjing-${versionName}-mapping.txt.gz`),gzipSync(mapping,{level:9}));
console.log(JSON.stringify({versionName,versionCode,bytes:bytes.length,sha256}));
