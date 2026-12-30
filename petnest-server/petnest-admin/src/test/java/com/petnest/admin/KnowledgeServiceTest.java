package com.petnest.admin;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.*;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.ai.document.Document;
import com.fasterxml.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
@SpringBootTest
class KnowledgeServiceTest {
 @Autowired CareService care;@Autowired ObjectMapper json;
 @Test void demoSynonymNoMatchAndVersionReplacement(){
  var env=new MockEnvironment();env.setActiveProfiles("demo");var vectors=mock(KnowledgeVectors.class);var service=new KnowledgeService(care,vectors,new AiProviders(env,json));
  assertTrue(service.search("怎么退订").stream().anyMatch(c->c.get("document").equals("cancellation")));assertTrue(service.search("火星天气预报").isEmpty());
  String code="kb"+UUID.randomUUID().toString().substring(0,8);service.replace(1,code,"接送规则","接送请提前预约。",0);service.replace(1,code,"接送规则","接送请提前两天预约。",1);
  assertTrue(service.search("接送").stream().filter(c->c.get("document").equals(code)).allMatch(c->c.get("text").toString().contains("两天")));verifyNoInteractions(vectors);
 }
 @Test void vectorFailureKeepsActiveVersionAndRetiredHitsAreFiltered(){
  var env=new MockEnvironment();env.setActiveProfiles("prod");env.setProperty("petnest.knowledge.retrieval","vector");var vectors=mock(KnowledgeVectors.class);var service=new KnowledgeService(care,vectors,new AiProviders(env,json));String code="kv"+UUID.randomUUID().toString().substring(0,8);
  long first=service.replace(1,code,"条款","旧店规",0);String old=care.db.queryForObject("select id from pn_knowledge_chunk where revision_id=?",String.class,first);
  doThrow(CareService.fail(503,"VECTOR_UNAVAILABLE")).when(vectors).add(any());assertThrows(BookingService.Failure.class,()->service.replace(1,code,"条款","失败版本",1));assertEquals(first,care.db.queryForObject("select active_revision from pn_knowledge_head where code=?",Long.class,code));
  doNothing().when(vectors).add(any());long next=service.replace(1,code,"条款","新店规",1);String current=care.db.queryForObject("select id from pn_knowledge_chunk where revision_id=?",String.class,next);
  when(vectors.search(anyString(),anyList())).thenReturn(List.of(new Document(old,"旧店规",Map.of()),new Document(current,"新店规",Map.of())));
  var result=service.search("条款");assertEquals(1,result.size());assertEquals("新店规",result.get(0).get("text"));
 }
 @Test void demoVectorRequiresExplicitSwitch(){var env=new MockEnvironment();env.setActiveProfiles("demo");env.setProperty("petnest.knowledge.retrieval","vector");var vectors=mock(KnowledgeVectors.class);var disabled=new KnowledgeService(care,vectors,new AiProviders(env,json));String off="dv"+UUID.randomUUID().toString().substring(0,8);disabled.replace(1,off,"本地店规","桌面默认仍走本地店规。",0);verifyNoInteractions(vectors);
  env.setProperty("KNOWLEDGE_VECTOR_ENABLED","true");var enabled=new KnowledgeService(care,vectors,new AiProviders(env,json));String code="dv"+UUID.randomUUID().toString().substring(0,8);long revision=enabled.replace(1,code,"桌面向量店规","桌面演示店规测试条目。",0);String chunk=care.db.queryForObject("select id from pn_knowledge_chunk where revision_id=?",String.class,revision);when(vectors.search(anyString(),anyList())).thenReturn(List.of(new Document(chunk,"桌面演示店规测试条目。",Map.of())));var hits=enabled.search("桌面店规");assertEquals(1,hits.size());assertEquals("桌面演示店规测试条目。",hits.get(0).get("text"));}
 @Test void prodUsesSelfBuiltLocalRetrievalWithoutVectorService(){
  var env=new MockEnvironment();env.setActiveProfiles("prod");var vectors=mock(KnowledgeVectors.class);var service=new KnowledgeService(care,vectors,new AiProviders(env,json));String code="self"+UUID.randomUUID().toString().substring(0,8);
  service.replace(1,code,"自建店规","寄养物品请提前标注并告知店员。",0);service.replace(1,code,"自建店规","寄养物品请提前标注，零食需密封。",1);
  var hits=service.search("零食需要密封吗");
  assertTrue(hits.stream().anyMatch(c->c.get("document").equals(code)&&c.get("version").toString().equals("2")&&c.get("text").toString().contains("密封")));
  assertTrue(service.search("火星天气预报").isEmpty());
  verifyNoInteractions(vectors);
 }
}
