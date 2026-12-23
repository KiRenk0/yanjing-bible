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
  notes:'八部经典新增 1,667 段白话检索释义，改进全部经典搜索；阅读页记住位置、跨卷续读、多选与四色划线；新增经文图片、每日经文与小组件、读经计划、朗读、主题浏览、从其他应用查找，以及可选下载的英文句意搜索。Android 保持原签名，可覆盖升级。',
  notesLocalized:{
    en:'Adds 1,667 modern-Chinese search glosses for eight classics and better all-texts search; the reader keeps your place, continues across books and supports verse selection and coloured highlights. Also new: share images, a passage of the day with a widget, reading plans, reading aloud, themes, look-up from other apps, and optional English meaning search. Android keeps its signing certificate.',
    'zh-CN':'八部经典新增 1,667 段白话检索释义，改进全部经典搜索；阅读页记住位置、跨卷续读、多选与四色划线；新增经文图片、每日经文与小组件、读经计划、朗读、主题浏览、从其他应用查找，以及可选下载的英文句意搜索。Android 保持原签名，可覆盖升级。',
    'zh-TW':'八部經典新增 1,667 段白話檢索釋義，改進全部經典搜尋；閱讀頁記住位置、跨卷續讀、多選與四色劃線；新增經文圖片、每日經文與小工具、讀經計劃、朗讀、主題瀏覽、從其他應用程式查找，以及可選下載的英文句意搜尋。Android 保持原簽名，可覆蓋升級。'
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
