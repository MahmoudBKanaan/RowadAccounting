const fs=require('node:fs');
const cacache=require(process.argv[2]);
const items=JSON.parse(fs.readFileSync(process.argv[3],'utf8').replace(/^\uFEFF/,''));
(async()=>{
 for(const i of items){
  await cacache.put(process.argv[4]+'/_cacache','make-fetch-happen:request-cache:'+i.resolved,
   fs.readFileSync(i.acquiredPath),{integrity:i.integrity,metadata:{url:i.resolved,reqHeaders:{},
    resHeaders:{'content-type':'application/octet-stream','cache-control':'public, immutable'},time:Date.now(),options:{}}});
 }
 console.log('Seeded '+items.length+' integrity-verified lockfile tarballs');
})().catch(()=>{console.error('Failed verified npm cache preparation');process.exit(1);});
