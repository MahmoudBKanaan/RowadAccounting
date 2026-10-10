import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { stripTypeScriptTypes } from 'node:module';
import { clearSessionClientState } from '../src/shared/api/client.ts';

// Execute the real cleanup module; rewrite only Node's extensionless import resolution.
let source=readFileSync(new URL('../src/app/session.ts',import.meta.url),'utf8');
for(const path of ['../shared/api/client','../shared/i18n/ar','./routePolicy']) {
  const url=new URL(path+'.ts',new URL('../src/app/session.ts',import.meta.url)).href;
  source=source.replaceAll('"'+path+'"',JSON.stringify(url));
}
const actual=await import('data:text/javascript;base64,'+Buffer.from(stripTypeScriptTypes(source)).toString('base64'));

test('session clear closes actual tracked owners revokes blobs and removes every private event cursor',()=>{
  const originalStorage=globalThis.sessionStorage, originalRevoke=URL.revokeObjectURL;
  const storage={'rowad.events.lastSeen.a':'7','rowad.events.lastSeen.b':'9','unrelated.preference':'keep'};
  Object.defineProperty(storage,'removeItem',{enumerable:false,value(key){delete this[key];}});
  globalThis.sessionStorage=storage;const revoked=[],calls=[];URL.revokeObjectURL=url=>revoked.push(url);
  const first={close(){calls.push('first.close');}},second={close(){calls.push('second.close');}};
  const sound={currentTime:99,pause(){calls.push('sound.pause');}};
  actual.trackSessionEventSource(first);actual.trackSessionEventSource(second);actual.trackNotificationSound(sound);
  actual.trackProtectedDownloadUrl('blob:private-a');actual.trackProtectedDownloadUrl('blob:private-b');
  const unregisterBroken=actual.registerSessionCleanup(()=>{calls.push('broken');throw Error('fixture');});
  const unregister=actual.registerSessionCleanup(()=>calls.push('last'));
  try {
    actual.clearSensitiveSessionState();
    assert.deepEqual(calls,['first.close','second.close','sound.pause','broken','last']);
    assert.equal(sound.currentTime,0);assert.deepEqual(revoked,['blob:private-a','blob:private-b']);
    assert.deepEqual(Object.keys(storage),['unrelated.preference']);
    unregisterBroken();unregister();calls.length=0;actual.clearSensitiveSessionState();assert.deepEqual(calls,[]);
  } finally {unregisterBroken();unregister();globalThis.sessionStorage=originalStorage;URL.revokeObjectURL=originalRevoke;clearSessionClientState();}
});
