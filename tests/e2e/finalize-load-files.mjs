import { request } from "@playwright/test";
import { createHash } from "node:crypto";

const origin="https://127.0.0.1:55445";
const files=[
  {user:"load22_employee_1",taskNumber:12,uploadId:"48490ded-6488-412f-b744-0e47ce764128"},
  {user:"load22_employee_2",taskNumber:4,uploadId:"158228d4-fbf3-4155-99bb-008f922fdb53"},
];
function taskId(n) {
  const hex=createHash("md5").update(`rowad-load-22-04-task-${n}`).digest("hex");
  return `${hex.slice(0,8)}-${hex.slice(8,12)}-${hex.slice(12,16)}-${hex.slice(16,20)}-${hex.slice(20)}`;
}
for(const item of files) {
  const context=await request.newContext({ignoreHTTPSErrors:true});
  try {
    const {token}=await (await context.get(origin+"/api/v1/auth/csrf")).json();
    const login=await context.post(origin+"/api/v1/auth/login",{
      headers:{"X-CSRF-TOKEN":token},data:{username:item.user,password:"Rowad-Test-2026!"}});
    if(login.status()!==200) throw new Error(`Login ${item.user}: ${login.status()}`);
    const csrf=(await (await context.get(origin+"/api/v1/auth/csrf")).json()).token;
    const id=taskId(item.taskNumber);
    const detailResponse=await context.get(origin+`/api/v1/tasks/${id}`);
    if(detailResponse.status()!==200) throw new Error(`Task ${id}: ${detailResponse.status()}`);
    const detail=await detailResponse.json();
    if(detail.status!=="CREATED" || detail.attachments.length!==1) throw new Error("Fixture task changed");
    const response=await context.put(origin+`/api/v1/tasks/${id}`,{
      headers:{"X-CSRF-TOKEN":csrf,"If-Match":`"${detail.version}"`},
      data:{title:detail.title,description:detail.description,conditions:detail.conditions,
        applicationOptions:detail.applicationOptions.map(option=>option.code),
        attachments:[{retainedFileId:detail.attachments[0].id,kind:"DESIGN",position:1},
          {uploadId:item.uploadId,kind:"MOCKUP",position:2}]}});
    if(response.status()!==200) throw new Error(`Finalize ${id}: ${response.status()} ${await response.text()}`);
    const after=await (await context.get(origin+`/api/v1/tasks/${id}`)).json();
    process.stdout.write(JSON.stringify({taskId:id,attachmentBytes:after.attachments.map(a=>a.byteSize)})+"\n");
  } finally {await context.dispose()}
}
