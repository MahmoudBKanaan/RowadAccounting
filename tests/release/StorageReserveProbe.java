package com.rowad.operations;

import java.io.IOException;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** Test-only driver against the sealed original executable classes. */
public final class StorageReserveProbe {
    private static final List<String> checks=new ArrayList<>();
    private static final long TOTAL=1_000_000_000_000L, REQUIRED=71_556_836_480L;
    private static StorageCapacityService service(long host,long upload,long database) {
        return new StorageCapacityService(()->new StorageCapacityService.Measurement(TOTAL,host,TOTAL,upload,17,23,database),50_000_000_000L,21_474_836_480L,1000,1);
    }
    private static void check(String name,boolean value){if(!value)throw new AssertionError(name);checks.add(name);}
    private static void level(String name,long host,long upload,long db,StorageCapacityService.Level level){
        var s=service(host,upload,db);check(name,s.snapshot().level()==level);
        if(level==StorageCapacityService.Level.BLOCKED){try{s.requireNewUpload();throw new AssertionError("admitted");}catch(BusinessRuleException e){check(name+"_503",e.status().value()==503&&e.code().equals("STORAGE_RESERVE")&&!e.getMessage().isBlank());}}
        else{s.requireNewUpload();check(name+"_admitted",true);}
    }
    public static void main(String[] args)throws Exception{
        var N=StorageCapacityService.Level.NORMAL;var W=StorageCapacityService.Level.WARNING;var C=StorageCapacityService.Level.CRITICAL;var B=StorageCapacityService.Level.BLOCKED;
        level("normal",TOTAL/2,TOTAL/2,1,N);
        level("reserve_equal_host",REQUIRED,TOTAL/2,1,B);
        level("reserve_equal_upload",TOTAL/2,REQUIRED,1,B);
        level("reserve_plus_one",REQUIRED+1,REQUIRED+1,1,C);
        level("reserve_minus_one",REQUIRED-1,TOTAL/2,1,B);
        level("host_80_percent",TOTAL/5,TOTAL/2,1,W);
        level("upload_80_percent",TOTAL/2,TOTAL/5,1,W);
        level("host_90_percent",TOTAL/10,TOTAL/2,1,C);
        level("upload_90_percent",TOTAL/2,TOTAL/10,1,C);
        level("database_80_percent",TOTAL/2,TOTAL/2,800,W);
        level("database_90_percent",TOTAL/2,TOTAL/2,900,C);
        level("database_headroom_equal",TOTAL/2,TOTAL/2,999,B);
        level("database_headroom_plus_one",TOTAL/2,TOTAL/2,998,C);
        level("database_at_budget",TOTAL/2,TOTAL/2,1000,B);
        level("database_above_budget",TOTAL/2,TOTAL/2,1001,B);
        long[][] invalid={{0,0,TOTAL,TOTAL/2,0,0,0},{TOTAL,-1,TOTAL,TOTAL/2,0,0,0},{TOTAL,TOTAL+1,TOTAL,TOTAL/2,0,0,0},{TOTAL,TOTAL/2,0,0,0,0,0},{TOTAL,TOTAL/2,TOTAL,-1,0,0,0},{TOTAL,TOTAL/2,TOTAL,TOTAL+1,0,0,0},{TOTAL,TOTAL/2,TOTAL,TOTAL/2,-1,0,0},{TOTAL,TOTAL/2,TOTAL,TOTAL/2,0,-1,0},{TOTAL,TOTAL/2,TOTAL,TOTAL/2,0,0,-1}};
        for(int i=0;i<invalid.length;i++){long[] v=invalid[i];var s=new StorageCapacityService(()->new StorageCapacityService.Measurement(v[0],v[1],v[2],v[3],v[4],v[5],v[6]),0,0,1000,1);check("invalid_measurement_"+i,s.snapshot().level()==B);}
        var failure=new StorageCapacityService(()->{throw new IOException("controlled");},0,0,1000,1);
        check("measurement_failure_blocks",failure.snapshot().level()==B);
        var overflow=new StorageCapacityService(()->new StorageCapacityService.Measurement(TOTAL,TOTAL/2,0,0,1),Long.MAX_VALUE,1,1000,1);
        check("budget_overflow_blocks",overflow.snapshot().level()==B);
        long[][] budgets={{-1,0,1000,1},{0,-1,1000,1},{0,0,0,1},{0,0,1000,-1}};
        for(int i=0;i<budgets.length;i++){long[] v=budgets[i];try{new StorageCapacityService(()->null,v[0],v[1],v[2],v[3]);throw new AssertionError("invalid budget accepted");}catch(IllegalArgumentException e){check("invalid_budget_"+i,true);}}
        var normal=service(TOTAL/2,TOTAL/2,1);var snap=normal.snapshot();
        check("measured_counters_preserved",snap.stagedBytes()==17&&snap.finalizedBytes()==23);
        check("upload_view_normal",normal.uploadView().level()==N&&normal.uploadView().messageAr().isEmpty());
        check("budget_values",normal.budget().hostReserveBytes()==50_000_000_000L&&normal.budget().backupForecastBytes()==21_474_836_480L&&normal.budget().databaseBudgetBytes()==1000);
        Instant now=Instant.parse("2026-10-06T12:00:00Z");Path dir=Files.createTempDirectory("rowad88-status-");Path p=dir.resolve("rowad-host-status.properties");
        try{
            var reader=new HostStatusReader(p.toAbsolutePath().toString(),Clock.fixed(now,ZoneOffset.UTC));
            check("configured_missing_host_unavailable",reader.configured()&&!reader.read().current());
            for(int h:new int[]{0,26,27}){Files.writeString(p,"schemaVersion=1\ncheckedAtUtc="+now.minus(Duration.ofHours(h))+"\ndiskTotalBytes="+TOTAL+"\ndiskUsableBytes="+REQUIRED+"\nclockState=PASSED\n");check("host_age_"+h,h==27?reader.read().availability().equals("STALE"):reader.read().current());}
            Files.writeString(p,"schemaVersion=1\nunknown=1\n");check("malformed_host_unavailable",!reader.read().current());
            Files.writeString(p,"x".repeat(513));check("oversized_host_unavailable",!reader.read().current());
            check("unconfigured_host_is_distinct",new HostStatusReader("",Clock.fixed(now,ZoneOffset.UTC)).read().availability().equals("NOT_CONFIGURED"));
        }finally{Files.deleteIfExists(p);Files.delete(dir);}
        System.out.println("ROWAD88_RESULT={\"state\":\"PASS\",\"checks\":"+checks.size()+",\"names\":[\""+String.join("\",\"",checks)+"\"],\"productionClassesRecompiled\":false}");
    }
}
