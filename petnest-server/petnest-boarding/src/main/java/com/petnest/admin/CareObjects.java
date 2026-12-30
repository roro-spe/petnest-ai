package com.petnest.admin;

import com.aliyun.oss.*;
import com.aliyun.oss.model.ObjectMetadata;
import java.io.*;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.*;

@Component
class CareObjects implements AutoCloseable {
    private final OSS client;
    private final String bucket;
    CareObjects(OSS client,String bucket){this.client=client;this.bucket=bucket;}
    @org.springframework.beans.factory.annotation.Autowired
    CareObjects(Environment env) {
        bucket=env.getProperty("OSS_BUCKET","");
        if(!env.getProperty("OSS_ENABLED",Boolean.class,false)){client=null;return;}
        if(bucket.isBlank()) throw new IllegalArgumentException("OSS_BUCKET required");
        String endpoint=env.getRequiredProperty("OSS_ENDPOINT");
        if(!endpoint.startsWith("https://")) throw new IllegalArgumentException("OSS requires HTTPS");
        client=new OSSClientBuilder().build(endpoint,env.getRequiredProperty("OSS_ACCESS_KEY_ID"),env.getRequiredProperty("OSS_ACCESS_KEY_SECRET"));
    }
    boolean enabled(){return client!=null;}
    String put(String id,byte[] bytes,String type){ return putKey("petnest/care/"+id,bytes,type); }
    String putHealth(String id,byte[] bytes,String type){ return putKey("petnest/health/"+id,bytes,type); }
    private String putKey(String key,byte[] bytes,String type){
        var meta=new ObjectMetadata();
        meta.setContentType(type);
        meta.setContentLength(bytes.length);
        try {client.putObject(bucket,key,new ByteArrayInputStream(bytes),meta);}
        catch(RuntimeException e){throw CareService.fail(503,"OSS_UPLOAD_FAILED");}
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            public void afterCompletion(int status){
                if(status==STATUS_ROLLED_BACK) client.deleteObject(bucket,key);
            }
        });
        return key;
    }
    byte[] read(String key){
        if(!enabled()) throw CareService.fail(503,"OSS_NOT_CONFIGURED");
        try(var object=client.getObject(bucket,key);var input=object.getObjectContent()){
            byte[] bytes=input.readNBytes(5242881);
            if(bytes.length>5242880) throw new IOException();
            return bytes;
        }catch(Exception e){throw CareService.fail(503,"OSS_READ_FAILED");}
    }
    public void close(){if(enabled()) client.shutdown();}
}
