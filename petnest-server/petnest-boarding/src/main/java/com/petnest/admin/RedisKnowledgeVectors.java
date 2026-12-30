package com.petnest.admin;
import java.util.*;
import java.net.URI;
import org.springframework.stereotype.Component;
import org.springframework.ai.document.*;
import org.springframework.ai.openai.*;
import org.springframework.ai.vectorstore.*;
import org.springframework.ai.vectorstore.redis.RedisVectorStore;
@Component
public class RedisKnowledgeVectors implements KnowledgeVectors {
 private final AiProviders config; private RedisVectorStore store;
 public RedisKnowledgeVectors(AiProviders config){this.config=config;}
 static RuntimeException failure(Throwable error){
  for(Throwable cause=error;cause!=null;cause=cause.getCause()){
   if(cause instanceof BookingService.Failure failure)return failure;
   String message=cause.getMessage();
   if(message!=null&&message.toLowerCase(Locale.ROOT).contains("dimension"))return CareService.fail(503,"VECTOR_DIMENSION_MISMATCH");
  }
  return CareService.fail(503,"VECTOR_UNAVAILABLE");
 }
 synchronized RedisVectorStore store(){
  if(!config.vectorKnowledge())throw CareService.fail(503,"VECTOR_DISABLED");
  if(store!=null)return store;
  redis.clients.jedis.JedisPooled client=null;
  try {var embedding=new OpenAiEmbeddingModel(config.api("EMBEDDING_"),MetadataMode.EMBED,OpenAiEmbeddingOptions.builder().model(config.config("EMBEDDING_MODEL")).dimensions(Integer.parseInt(config.config("EMBEDDING_DIMENSIONS"))).build(),org.springframework.retry.support.RetryTemplate.builder().maxAttempts(1).build());
   String index=config.env.getProperty("VECTOR_INDEX","petnest-prod-knowledge");if(!index.matches("[A-Za-z0-9_-]{1,64}"))throw CareService.fail(503,"INVALID_VECTOR_CONFIG");
   client=new redis.clients.jedis.JedisPooled(URI.create(config.config("VECTOR_URL")));
   String fingerprint=org.springframework.util.DigestUtils.md5DigestAsHex((config.config("EMBEDDING_BASE_URL")+"|"+config.config("EMBEDDING_MODEL")+"|"+config.config("EMBEDDING_DIMENSIONS")).getBytes(java.nio.charset.StandardCharsets.UTF_8));String meta=index+":model-config";client.setnx(meta,fingerprint);if(!fingerprint.equals(client.get(meta)))throw CareService.fail(503,"VECTOR_CONFIG_MISMATCH");var candidate=RedisVectorStore.builder(client,embedding).indexName(index).prefix(index+":doc:").metadataFields(RedisVectorStore.MetadataField.tag("revisionId")).initializeSchema(true).build();candidate.afterPropertiesSet();store=candidate;return store;
  }catch(RuntimeException e){if(client!=null)client.close();throw failure(e);}
 }
 @jakarta.annotation.PreDestroy public synchronized void close(){if(store!=null)store.getJedis().close();}
 public void add(List<Document> documents){try{store().add(documents);}catch(RuntimeException e){throw failure(e);}}
 public List<Document> search(String query,List<String> revisions){if(revisions.isEmpty())return List.of();try{return store().similaritySearch(SearchRequest.builder().query(query).topK(5).similarityThreshold(0.65).filterExpression("revisionId in ["+revisions.stream().map(s->"'"+s+"'").reduce((a,b)->a+","+b).orElse("")+"]").build());}catch(RuntimeException e){throw failure(e);}}
}
