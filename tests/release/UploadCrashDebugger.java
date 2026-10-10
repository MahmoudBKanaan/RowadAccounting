import com.sun.jdi.*;
import com.sun.jdi.connect.*;
import com.sun.jdi.event.*;
import com.sun.jdi.request.*;
import java.util.*;
/** Test-only debugger: suspend original bytecode at a recorded line, await external SIGKILL. */
public final class UploadCrashDebugger {
 public static void main(String[] args)throws Exception {
  AttachingConnector c=Bootstrap.virtualMachineManager().attachingConnectors().stream().filter(x->x.name().equals("com.sun.jdi.SocketAttach")).findFirst().orElseThrow();
  var a=c.defaultArguments();a.get("hostname").setValue("127.0.0.1");a.get("port").setValue(args[0]);a.get("timeout").setValue("10000");VirtualMachine vm=c.attach(a);
  String type=args[1];boolean exit=args[2].startsWith("exit:");int line=exit?0:Integer.parseInt(args[2]),ignore=Integer.parseInt(args[3]);var types=vm.classesByName(type);if(types.size()!=1)throw new AssertionError("Expected one already-loaded original class: "+type);
  var locations=exit?List.<Location>of():types.getFirst().locationsOfLine(line);if(!exit&&locations.isEmpty())throw new AssertionError("Original executable lacks line location "+line);
  if(exit){var b=vm.eventRequestManager().createMethodExitRequest();b.addClassFilter(type);b.setSuspendPolicy(EventRequest.SUSPEND_ALL);b.enable();}
  else for(Location l:locations){var b=vm.eventRequestManager().createBreakpointRequest(l);b.setSuspendPolicy(EventRequest.SUSPEND_ALL);b.enable();}
  System.out.println("{\"state\":\"READY\",\"className\":\""+type+"\",\"line\":"+line+",\"methodExit\":"+exit+",\"locations\":"+locations.size()+",\"bytecodeModified\":false}");System.out.flush();
  boolean hit=false;int seen=0;
  try {while(true){EventSet set=vm.eventQueue().remove(60000);if(set==null)throw new AssertionError("No debugger event within deadline");boolean resume=true;
   for(Event e:set){if(e instanceof BreakpointEvent || e instanceof MethodExitEvent x&&x.method().name().equals(args[2].substring(5))){LocatableEvent b=(LocatableEvent)e;seen++;if(seen>ignore){if(hit)throw new AssertionError("Multiple crash targets");hit=true;resume=false;Location l=b.location();
     System.out.println("{\"state\":\"HIT\",\"className\":\""+l.declaringType().name()+"\",\"method\":\""+l.method().name()+"\",\"sourceName\":\""+l.sourceName()+"\",\"line\":"+l.lineNumber()+",\"codeIndex\":"+l.codeIndex()+",\"threadId\":"+b.thread().uniqueID()+",\"methodExit\":"+exit+",\"hits\":"+seen+",\"suspendAll\":true,\"bytecodeModified\":false}");System.out.flush();}}
    if(e instanceof VMDisconnectEvent){if(!hit)throw new AssertionError("Disconnected before crash boundary");System.out.println("{\"state\":\"DISCONNECTED_AFTER_HIT\"}");return;}
    if(e instanceof VMDeathEvent && !hit)throw new AssertionError("VM ended before boundary");
   }if(resume&&!hit)set.resume();
  }}catch(VMDisconnectedException e){if(!hit)throw e;System.out.println("{\"state\":\"DISCONNECTED_AFTER_HIT\"}");}
 }
}
