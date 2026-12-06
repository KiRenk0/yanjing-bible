// Explicitly publishes the already reviewed, tested build. No credentials are saved.
// Usage: node --use-system-ca scripts/publish-github.mjs
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import {spawn} from 'node:child_process';
const root=path.resolve(import.meta.dirname,'..');
const repository='KiRenk0/yanjing-bible';
const metadata=JSON.parse(fs.readFileSync(path.join(root,'dist/update.json'),'utf8'));
const tag=`v${metadata.versionName}`;
const names=[`yanjing-${metadata.versionName}.apk`,'update.json','SHA256SUMS.txt',`yanjing-${metadata.versionName}-source.zip`,'verification.json',`yanjing-${metadata.versionName}-mapping.txt.gz`,`yanjing-${metadata.versionName}-arm64-v8a.apk`];
const hashes=new Map(names.map(name=>[name,crypto.createHash('sha256').update(fs.readFileSync(path.join(root,'dist',name))).digest('hex')]));
if(hashes.get(names[0])!==metadata.sha256) throw Error('APK does not match update.json');
const verified=JSON.parse(fs.readFileSync(path.join(root,'dist/verification.json'),'utf8'));
if(verified.version!==metadata.versionName || verified.versionCode!==metadata.versionCode || verified.apkSha256!==metadata.sha256 || verified.sourceSha256!==hashes.get(names[3]) || verified.tests<1 || verified.failures!==0 || verified.lint?.errors!==0) throw Error('Release artifacts do not match successful verification');
if(verified.mappingSha256!==hashes.get(names[5])) throw Error('R8 mapping does not match verified build');
if(verified.arm64?.apkSha256!==hashes.get(names[6]) || verified.arm64.apkSha256!==metadata.arm64?.sha256)throw Error('ARM64 artifact does not match successful verification');
if(verified.updateDatabase?.publicNoArgumentConstructor!==true || verified.updateDatabase.checkedArtifact!==names[0])throw Error('Minified update database constructor was not verified');
const gradle=fs.readFileSync(path.join(root,'app/build.gradle.kts'),'utf8');
if(gradle.match(/versionName\s*=\s*"([0-9.]+)"/)[1]!==metadata.versionName || Number(gradle.match(/versionCode\s*=\s*(\d+)/)[1])!==metadata.versionCode) throw Error('Release metadata does not match source version');

async function git(args,input){
 return await new Promise((resolve,reject)=>{
  const process=spawn('git',args,{cwd:root,env:{...globalThis.process.env,GCM_INTERACTIVE:'Never',GIT_TERMINAL_PROMPT:'0'},windowsHide:true});
  let stdout='',stderr='';process.stdout.on('data',d=>stdout+=d);process.stderr.on('data',d=>stderr+=d);
  process.on('error',reject);process.on('exit',code=>code===0?resolve(stdout):reject(Error(`git ${args[0]} failed: ${stderr.slice(0,1200)}`)));
  process.stdin.end(input);
 });
}
// Source packaging/verification includes exactly Git-tracked files. Untracked
// personal work stays local and does not prevent publishing the reviewed commit.
if((await git(['status','--porcelain','--untracked-files=no'])).trim()) throw Error('Commit reviewed source before publishing');
if((await git(['branch','--show-current'])).trim()!=='main') throw Error('Publish from the verified main branch');
const sourceHead=(await git(['rev-parse','HEAD'])).trim();
if(verified.sourceCommit!==sourceHead)throw Error('Verified source does not match the release commit');
if((await git(['tag','--list',tag])).trim() && (await git(['rev-parse',`${tag}^{commit}`])).trim()!==sourceHead) throw Error('Existing release tag does not match verified source');
const tracked=(await git(['ls-files','-z'])).split('\0').filter(Boolean);
if(tracked.some(n=>/(^|\/)(\.tools|local.properties|signing.properties|dist)(\/|$)|\.(jks|keystore|p12)$/i.test(n))) throw Error('Private/build files must not be tracked');
let token=process.env.GITHUB_TOKEN;
if(!token){
 const credentials=await git(['credential','fill'],'protocol=https\nhost=github.com\n\n');
 token=credentials.split(/\r?\n/).find(s=>s.startsWith('password='))?.slice(9);
}
if(!token) throw Error('GitHub authentication unavailable');
const headers={Authorization:`Bearer ${token}`,Accept:'application/vnd.github+json','X-GitHub-Api-Version':'2022-11-28','User-Agent':'YanJing-Publisher'};
async function api(method,route,body){
 const response=await fetch('https://api.github.com'+route,{method,headers:{...headers,...(body?{'Content-Type':'application/json'}:{})},body:body?JSON.stringify(body):undefined,signal:AbortSignal.timeout(30000)});
 if(response.status===404)return null;
 const value=response.status===204?{}:await response.json();
 if(!response.ok)throw Error(`GitHub ${method} ${route}: ${response.status} ${value.message??''}`);
 return value;
}
const user=await api('GET','/user');
if(user.login!=='KiRenk0')throw Error('Authenticated account is not the intended repository owner');
let repo=await api('GET',`/repos/${repository}`);
if(!repo)repo=await api('POST','/user/repos',{name:'yanjing-bible',description:'盐筋：Material 3 Expressive 中文圣经 Android 应用，离线句意检索、多模式搜索与安全更新。',private:false,has_wiki:false,auto_init:false});
console.log('Repository ready: '+repo.html_url);
await api('PATCH',`/repos/${repository}`,{description:'盐筋：SwiftUI 原生 iOS 与 Android 离线经典检索，支持英／简中／繁中界面；圣经、古兰经及儒释道，原文、句意搜索、阅读与收藏。'});
if(!(await git(['remote'])).split(/\r?\n/).includes('origin'))await git(['remote','add','origin',repo.clone_url]);
if((await git(['remote','get-url','origin'])).trim()!==repo.clone_url)throw Error('Unexpected git remote');
await git(['push','-u','origin','main']);
if(!(await git(['tag','--list',tag])).trim())await git(['tag','-a',tag,'-m',`盐筋 ${tag}`]);
await git(['push','origin',tag]);
const body=fs.readFileSync(path.join(root,`docs/release-${metadata.versionName}.md`),'utf8');
let release=await api('GET',`/repos/${repository}/releases/tags/${tag}`);
if(!release)release=(await api('GET',`/repos/${repository}/releases?per_page=100`))?.find(r=>r.tag_name===tag);
if(release && !release.draft)throw Error('This release is already published; refusing to overwrite it');
if(!release)throw Error('The successful main-branch iOS workflow must stage the draft release first');
const iosAsset=release.assets.find(a=>a.name==='ios-verification.json');
if(!iosAsset)throw Error('Verified iOS build is missing');
const iosResponse=await fetch(`https://api.github.com/repos/${repository}/releases/assets/${iosAsset.id}`,{headers:{...headers,Accept:'application/octet-stream'},signal:AbortSignal.timeout(60000)});
if(!iosResponse.ok)throw Error('Cannot read iOS verification');
const iosBytes=Buffer.from(await iosResponse.arrayBuffer());
if('sha256:'+crypto.createHash('sha256').update(iosBytes).digest('hex')!==iosAsset.digest)throw Error('iOS verification digest mismatch');
const ios=JSON.parse(iosBytes);
if(ios.sourceCommit!==sourceHead || ios.version!==metadata.versionName || ios.failures!==0 || ios.tests<10 || ios.corpusFilesVerified<59)throw Error('iOS build does not match the tested release commit');
if(ios.devotions?.prayers!==12 || ios.devotions?.mysteries!==20 || ios.devotions?.catalogSha256!==verified.devotions?.catalogSha256)throw Error('Shared devotional resources were not verified on both platforms');
for(const file of ios.artifacts) {
 if(!release.assets.some(a=>a.name===file.name && a.size===file.bytes && a.digest===`sha256:${file.sha256}`))throw Error('iOS asset mismatch: '+file.name);
}
for(const name of ['ios-SHA256SUMS.txt','ios-test-summary.json','yanjing-xcode-project.zip'])if(!release.assets.some(a=>a.name===name))throw Error('Missing iOS release evidence: '+name);
for(const name of names){
 const existing=release.assets?.find(a=>a.name===name);
 if(existing?.digest===`sha256:${hashes.get(name)}`){console.log('Verified existing asset: '+name);continue;}
 if(existing)await api('DELETE',`/repos/${repository}/releases/assets/${existing.id}`);
 const bytes=fs.readFileSync(path.join(root,'dist',name));
 console.log(`Uploading ${name} (${bytes.length} bytes)`);
 const response=await fetch(release.upload_url.replace(/\{.*$/,'')+'?name='+encodeURIComponent(name),{method:'POST',headers:{...headers,'Content-Type':name.endsWith('.json')?'application/json':'application/octet-stream','Content-Length':String(bytes.length)},body:bytes,signal:AbortSignal.timeout(300000)});
 const asset=await response.json();
 if(!response.ok || asset.size!==bytes.length || asset.state!=='uploaded' || asset.digest!==`sha256:${hashes.get(name)}`)throw Error(`Upload verification failed: ${name} (${response.status})`);
 console.log('Verified asset: '+name);
}
const refreshed=await api('GET',`/repos/${repository}/releases/${release.id}`);
if(!names.every(name=>refreshed.assets.some(a=>a.name===name && a.digest===`sha256:${hashes.get(name)}`)))throw Error('Incomplete draft release');
release=await api('PATCH',`/repos/${repository}/releases/${release.id}`,{draft:false,prerelease:false,make_latest:'true',target_commitish:sourceHead,name:`盐筋 ${tag} · 跨经典检索、笔记备份与对照阅读`,body});
await api('PUT',`/repos/${repository}/topics`,{names:['android','ios','swift','swiftui','bible','quran','analects','chinese','jetpack-compose','material3','offline','semantic-search','localization']});
fs.writeFileSync(path.join(root,'dist/publication.json'),JSON.stringify({repository:repo.html_url,release:release.html_url,tag,assets:release.assets.map(a=>({name:a.name,size:a.size,digest:a.digest,url:a.browser_download_url}))},null,2));
console.log('Published: '+release.html_url);
