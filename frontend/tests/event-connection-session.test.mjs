import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { stripTypeScriptTypes } from 'node:module';

let session=readFileSync(new URL('../src/app/session.ts',import.meta.url),'utf8');
for(const path of ['../shared/api/client','../shared/i18n/ar','./routePolicy'])session=session.replaceAll('"'+path+'"',JSON.stringify(new URL(path+'.ts',new URL('../src/app/session.ts',import.meta.url)).href));
const sessionUrl='data:text/javascript;base64,'+Buffer.from(stripTypeScriptTypes(session)).toString('base64');
const actualSession=await import(sessionUrl);
let source=readFileSync(new URL('../src/app/EventConnection.tsx',import.meta.url),'utf8');
source=source.replace('import { useEffect } from "react";','const useEffect = (fn) => { globalThis.eventFixture.cleanup = fn(); };');
source=source.replace('"../shared/api/client"',JSON.stringify(new URL('../src/shared/api/client.ts',import.meta.url).href));
source=source.replace('import { setEventTransport } from "../shared/events/eventTransport";','const setEventTransport = (value) => { globalThis.eventFixture.transport = value; };');
source=source.replace('"./session"',JSON.stringify(sessionUrl));
const {EventConnection}=await import('data:text/javascript;base64,'+Buffer.from(stripTypeScriptTypes(source)).toString('base64'));
const me={id:'owner-a',mustChangePassword:false,permissions:['orders.read.own']};
function fixture(overrides={}) {
 const original={window:globalThis.window,document:globalThis.document,sessionStorage:globalThis.sessionStorage,EventSource:globalThis.EventSource};
 const cursors=new Map(),sources=[],timeouts=new Map(),intervals=new Map(),listeners=new Map();let next=0;
 globalThis.eventFixture={};globalThis.window={setTimeout(fn,ms){const id=++next;timeouts.set(id,{fn,ms});return id;},clearTimeout(id){timeouts.delete(id);},setInterval(fn,ms){const id=++next;intervals.set(id,{fn,ms});return id;},clearInterval(id){intervals.delete(id);}};
 globalThis.document={hidden:false,addEventListener(name,fn){listeners.set(name,fn);},removeEventListener(name,fn){if(listeners.get(name)===fn)listeners.delete(name);}};
 globalThis.sessionStorage={getItem:key=>cursors.get(key)??null,setItem:(key,value)=>cursors.set(key,value),removeItem:key=>cursors.delete(key)};
 globalThis.EventSource=class {constructor(url){this.url=url;this.handlers=new Map();this.closed=false;sources.push(this);}addEventListener(name,fn){this.handlers.set(name,fn);}close(){this.closed=true;}emit(name,data){this.handlers.get(name)?.({data:JSON.stringify(data)});}};
 const calls={ready:0,notice:0,poll:0,revalidate:0};
 EventConnection({me,onReady(){calls.ready++;},async onPoll(){calls.poll++;},async onGap(){},onBacklog(){},onNotice(){calls.notice++;},async onRevalidate(){calls.revalidate++;},...overrides});
 return {cursors,sources,timeouts,intervals,listeners,calls,close(){globalThis.eventFixture.cleanup?.();actualSession.clearSensitiveSessionState();Object.assign(globalThis,original);delete globalThis.eventFixture;}};
}
test('session cleanup stops reconnect fallback timers and ignores queued old events',async()=>{
 const f=fixture();try {const first=f.sources[0];first.onerror();const retry=f.timeouts.values().next().value;assert.equal(retry.ms,1000);assert.equal(first.closed,true);
  actualSession.clearSensitiveSessionState();assert.equal(f.timeouts.size,0);assert.equal(f.intervals.size,0);assert.equal(f.listeners.size,0);
  first.emit('ready',{highWater:50});first.emit('change',{eventId:51,type:'ORDER_PAID',entityId:'old',entityVersion:1});await retry.fn();
  assert.equal(f.sources.length,1);assert.equal(f.calls.ready,0);assert.equal(f.calls.notice,0);assert.equal(f.cursors.size,0);
 } finally {f.close();}
});
test('pending replay-gap reconciliation cannot restore an old account cursor after cleanup',async()=>{
 let release;const promise=new Promise(r=>release=r);const f=fixture({onGap:()=>promise});try {
  f.sources[0].emit('replay-gap',{reason:'RETENTION_EXPIRED',resumeAfter:77});actualSession.clearSensitiveSessionState();release();await promise;await Promise.resolve();
  assert.equal(f.cursors.size,0,'Stopped event connection must not resurrect a private cursor');
 } finally {f.close();}
});
test('reconnect revalidates the complete session before reopening and honors identity-boundary cleanup',async()=>{
 const f=fixture({async onRevalidate(){f.calls.revalidate++;actualSession.clearSensitiveSessionState();}});try {
  f.sources[0].onerror();const retry=f.timeouts.values().next().value;await retry.fn();assert.equal(f.calls.revalidate,1);assert.equal(f.sources.length,1);
 } finally {f.close();}
});
