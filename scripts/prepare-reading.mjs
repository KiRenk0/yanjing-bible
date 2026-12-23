// Validate the curated passages in data/reading.json and work out each reading plan's days.
// Android and iOS read the same generated files, so both show the same day and theme.
import fs from 'node:fs';
import path from 'node:path';
import {Converter} from 'opencc-js';
const root=path.resolve(import.meta.dirname,'..');
const assets=path.join(root,'app/src/main/assets');
const traditional=Converter({from:'cn',to:'tw'});
const source=JSON.parse(fs.readFileSync(path.join(root,'data/reading.json'),'utf8'));
const corpora=new Map();
const corpus=id=>{
 if(!corpora.has(id))corpora.set(id,new Map(fs.readFileSync(path.join(assets,'bibles',id+'.tsv'),'utf8').split('\n')
  .filter(line=>line&&!line.startsWith('#')).map(line=>line.split('\t')).map(f=>[f.slice(0,3).join(':'),f[3]])));
 return corpora.get(id);
};
const byBook={67:'quran_zh',68:'analects',69:'daxue',70:'zhongyong',71:'mengzi',72:'heart_sutra',73:'diamond_sutra',74:'tao_te_ching',75:'zhuangzi',76:'lotus_sutra'};
const groups={bible:[1,66],quran:[67,67],confucian:[68,71],buddhist:[72,73],taoist:[74,75]};
const text=key=>{
 const value=corpus(byBook[Number(key.split(':')[0])]??'cuvs').get(key);
 if(!value)throw Error('Missing passage '+key);
 return value;
};
const title=([zh,en])=>({zhHans:zh,zhHant:traditional(zh),en});
const unique=(items,label)=>{if(new Set(items).size!==items.length)throw Error('Duplicate in '+label);return items;};

unique(source.themes.map(t=>t.id),'themes');
const themes=source.themes.map(theme=>{
 unique(theme.keys,theme.id).forEach(text);
 return {id:theme.id,title:title(theme.title),keys:theme.keys};
});

const daily={};
for(const [group,keys]of Object.entries(source.daily)){
 const [first,last]=groups[group];
 for(const key of unique(keys,group)){
  const book=Number(key.split(':')[0]);
  if(book<first||book>last)throw Error(`${key} is not in ${group}`);
  // A widget and a card show the whole passage; never shorten scripture to fit.
  if([...text(key)].length>150)throw Error(`${key} is too long for a daily passage`);
 }
 daily[group]=keys;
}

// Balance the days by the amount of text without splitting a chapter, unless the plan is by verse.
function balanced(units,days){
 if(units.length<days)throw Error('Fewer units than days');
 const total=units.reduce((sum,unit)=>sum+unit.weight,0),result=[];
 let index=0,used=0;
 for(let day=1;day<=days;day++){
  const target=total*day/days,picked=[];
  while(index<units.length&&(picked.length===0||(units.length-index>days-day&&used+units[index].weight/2<=target))){
   picked.push(units[index]);used+=units[index].weight;index++;
  }
  result.push(picked);
 }
 while(index<units.length)result.at(-1).push(units[index++]);
 return result;
}
const plans=source.plans.map(plan=>{
 const verses=[...corpus(plan.corpus)].map(([key,value])=>({key:key.split(':').map(Number),weight:[...value].length}))
  .filter(({key:[book]})=>book>=plan.books[0]&&book<=plan.books[1]);
 const chapters=[];
 for(const verse of verses){
  const [book,chapter]=verse.key,last=chapters.at(-1);
  if(last&&last.key[0]===book&&last.key[1]===chapter){last.weight+=verse.weight;last.end=verse.key;}
  else chapters.push({key:verse.key,end:verse.key,weight:verse.weight});
 }
 let days;
 if(plan.starts){
  const starts=plan.starts.map(s=>verses.findIndex(v=>v.key.slice(1).join(':')===s));
  if(starts.length!==plan.days||starts[0]!==0||starts.some((s,i)=>s<0||(i&&s<=starts[i-1])))throw Error('Invalid parts: '+plan.id);
  days=starts.map((start,i)=>verses.slice(start,starts[i+1]??verses.length));
 }else if(plan.unit==='even'){
  if(chapters.length%plan.days)throw Error('Uneven chapters: '+plan.id);
  const size=chapters.length/plan.days;
  days=Array.from({length:plan.days},(_,i)=>chapters.slice(i*size,(i+1)*size));
 }else days=balanced(plan.unit==='verse'?verses:chapters,plan.days);
 // One segment per book: [book, first chapter, first verse, last chapter, last verse].
 const segments=days.map(units=>{
  const result=[];
  for(const unit of units){
   const end=unit.end??unit.key,last=result.at(-1);
   if(last&&last[0]===unit.key[0]){last[3]=end[1];last[4]=end[2];}
   else result.push([unit.key[0],unit.key[1],unit.key[2],end[1],end[2]]);
  }
  return result;
 });
 const covered=days.flat().reduce((sum,unit)=>sum+unit.weight,0),expected=verses.reduce((sum,verse)=>sum+verse.weight,0);
 if(segments.length!==plan.days||segments.some(day=>!day.length)||covered!==expected)throw Error('Incomplete plan: '+plan.id);
 return {id:plan.id,title:title(plan.title),corpus:plan.corpus,days:segments};
});
unique(plans.map(p=>p.id),'plans');

const target=path.join(assets,'reading');fs.mkdirSync(target,{recursive:true});
const write=(name,value)=>fs.writeFileSync(path.join(target,name),JSON.stringify(value)+'\n');
write('themes.json',themes);write('daily.json',daily);write('plans.json',plans);
console.log(`Reading data: ${themes.length} themes, ${Object.values(daily).flat().length} daily passages, ${plans.length} plans.`);
if(process.argv.includes('--print')){
 for(const [group,keys]of Object.entries(daily))for(const key of keys)console.log(group,key,text(key));
 for(const plan of plans)console.log(plan.id,plan.days.length,JSON.stringify(plan.days.slice(0,3)),JSON.stringify(plan.days.at(-1)));
}
