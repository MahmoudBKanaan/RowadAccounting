import { createHash } from "node:crypto";
import { createReadStream } from "node:fs";
import { mkdir, stat, writeFile } from "node:fs/promises";
import { execFileSync } from "node:child_process";
import { join } from "node:path";

const root="C:/RowadBuildCache/disposable/22-04-load-uploads/final";
const psql="C:/RowadBuildTools/postgresql-17.11/pgsql/bin/psql.exe";
const sql="select storage_key,sha256,byte_size from file_object where id in " +
  "(select file_id from task_attachment) order by storage_key";
const output=execFileSync(psql,["-X","-At","-F","|","-h","127.0.0.1","-p","55435",
  "-U","postgres","-d","rowad_load_2204","-c",sql],{
  encoding:"utf8",env:{...process.env,PGPASSWORD:process.env.PGPASSWORD??"postgres"},
  maxBuffer:8*1024*1024});
const rows=output.trim().split(/\r?\n/).map(line=>line.split("|"));
if(rows.length!==18_252) throw new Error(`Expected 18252 final references, found ${rows.length}`);
let verifiedBytes=0;
const failures=[];
for(const [key,expectedHash,expectedSize] of rows) {
  const path=join(root,key,"blob");
  try {
    const metadata=await stat(path);
    if(metadata.size!==Number(expectedSize)) {failures.push({key,reason:"size"});continue}
    const digest=createHash("sha256");
    for await(const chunk of createReadStream(path)) digest.update(chunk);
    if(digest.digest("hex")!==expectedHash) failures.push({key,reason:"hash"});
    verifiedBytes+=metadata.size;
  } catch {failures.push({key,reason:"missing"})}
}
const result={database:"rowad_load_2204",fileCount:rows.length,verifiedBytes,
  failureCount:failures.length,failures:failures.slice(0,20),pass:failures.length===0};
const evidence=new URL("../evidence/performance/",import.meta.url);
await mkdir(evidence,{recursive:true});
await writeFile(new URL("final-file-verification.json",evidence),JSON.stringify(result,null,2)+"\n");
process.stdout.write(JSON.stringify(result)+"\n");
if(!result.pass) process.exitCode=1;
