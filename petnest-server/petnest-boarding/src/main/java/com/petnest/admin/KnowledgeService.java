package com.petnest.admin;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.ai.document.Document;
@Service
public class KnowledgeService {
 final CareService care; final KnowledgeVectors vectors; final AiProviders config;
 public KnowledgeService(CareService care,KnowledgeVectors vectors,AiProviders config){this.care=care;this.vectors=vectors;this.config=config;}
 public long replace(long actor,String code,String title,String content,long expected){
  if(code==null||!code.matches("[a-zA-Z0-9_-]{1,32}")||title==null||title.isBlank()||title.length()>100||content==null||content.isBlank()||content.length()>20000||expected<0)throw CareService.fail(422,"INVALID_KNOWLEDGE");
  long revision=care.tx.execute(s->{care.booking.lock("select id from pn_inventory_mutex where id=1 for update");var heads=care.db.queryForList("select version from pn_knowledge_head where code=? for update",code);if(heads.isEmpty()){if(expected!=0)throw CareService.fail(409,"VERSION_CONFLICT");care.db.update("insert into pn_knowledge_head(code) values(?)",code);}else if(((Number)heads.get(0).get("version")).longValue()!=expected)throw CareService.fail(409,"VERSION_CONFLICT");var keys=new org.springframework.jdbc.support.GeneratedKeyHolder();care.db.update(c->{var q=c.prepareStatement("insert into pn_knowledge_revision(code,title,content,state,actor_id,index_source) values(?,?,?,'INDEXING',?,?)",new String[]{"id"});q.setString(1,code);q.setString(2,title);q.setString(3,content);q.setLong(4,actor);q.setString(5,config.knowledgeMode());return q;},keys);return keys.getKey().longValue();});
  try {
   var documents=new ArrayList<Document>();int section=0;
   for(int offset=0;offset<content.length();offset+=720){String chunk=content.substring(offset,Math.min(content.length(),offset+800));String id=UUID.randomUUID().toString();care.db.update("insert into pn_knowledge_chunk(id,revision_id,section_no,content) values(?,?,?,?)",id,revision,++section,chunk);documents.add(new Document(id,title+"："+chunk,Map.of("revisionId",String.valueOf(revision))));if(offset+800>=content.length())break;}
   if(config.vectorKnowledge())vectors.add(documents);
   care.tx.executeWithoutResult(s->{care.booking.lock("select code from pn_knowledge_head where code=? for update",code);if(care.db.update("update pn_knowledge_head set active_revision=?,version=version+1 where code=? and version=?",revision,code,expected)!=1)throw CareService.fail(409,"VERSION_CONFLICT");care.db.update("update pn_knowledge_revision set state='RETIRED' where code=? and state in ('ACTIVE','LOCAL_ONLY')",code);care.db.update("update pn_knowledge_revision set state='ACTIVE' where id=?",revision);});return revision;
  } catch(RuntimeException e){care.db.update("update pn_knowledge_revision set state='FAILED' where id=?",revision);throw e;}
 }
 public List<Map<String,Object>> search(String query){
  if(query==null||query.isBlank()||query.length()>2000)throw CareService.fail(422,"INVALID_QUERY");

  var out=new ArrayList<Map<String,Object>>();
  if(!config.vectorKnowledge()){
   var chunks=care.db.queryForList("select r.id,r.code,r.title,h.version,coalesce(c.content,r.content) content,coalesce(c.section_no,1) section_no from pn_knowledge_head h join pn_knowledge_revision r on r.id=h.active_revision left join pn_knowledge_chunk c on c.revision_id=r.id where r.state in ('ACTIVE','LOCAL_ONLY') order by r.id,c.section_no");
   out.addAll(localSearch(query,chunks));
  }else{
   var active=care.db.queryForList("select r.id from pn_knowledge_head h join pn_knowledge_revision r on r.id=h.active_revision where r.state='ACTIVE' and r.index_source='REDIS_VECTOR'");
   if(active.isEmpty())throw CareService.fail(409,"KNOWLEDGE_NOT_INDEXED");
   var hits=vectors.search(query,active.stream().map(r->r.get("id").toString()).toList());
   for(var hit:hits){var rows=care.db.queryForList("select r.id,r.code,r.title,h.version,c.content,c.section_no from pn_knowledge_chunk c join pn_knowledge_revision r on r.id=c.revision_id join pn_knowledge_head h on h.active_revision=r.id where c.id=? and r.state='ACTIVE' and r.index_source='REDIS_VECTOR'",hit.getId());if(!rows.isEmpty()){var row=rows.get(0);out.add(citation(row,row.get("content").toString(),row.get("section_no").toString()));}}
  }
  return out.stream().limit(5).toList();
 }
 /** 自建本地检索：店规关键词/同义词命中 + 查询字符 n-gram 匹配，不依赖外部向量服务。 */
 private List<Map<String,Object>> localSearch(String query,List<Map<String,Object>> active){
  var aliases=Map.of("arrival",List.of("入店","准备","资料","疫苗"),"pickup",List.of("接送","几点","时间"),"cleaning",List.of("清洁","消毒","交接"),"cancellation",List.of("取消","撤销","退订"),"belongings",List.of("物品","行李","自带","用品"));
  var stop=Set.of("如何","怎么","什么","可以","需要","是否","请问","一下","我们","你们","这个","那个","哪些","哪里","的话","有没","没有","还是","以及","然后","但是","因为","所以","如果","就是","不是","知道","告诉","帮我","我想","想要","怎样","为什么","吗呢","一个","能不","不能","有么","有哪","有什","么时","候可");
  String compact=query.replaceAll("[\\s，。？！,.?!、；;：:（）()]+","").toLowerCase(Locale.ROOT);
  var grams=new LinkedHashSet<String>();
  for(int n=2;n<=Math.min(4,compact.length());n++)for(int i=0;i+n<=compact.length();i++){String g=compact.substring(i,i+n);if(!stop.contains(g))grams.add(g);}
  record Hit(double score,int position,Map<String,Object> row){}
  var hits=new ArrayList<Hit>();
  for(var row:active){
   String title=row.get("title").toString(),content=row.get("content").toString(),lower=content.toLowerCase(Locale.ROOT);
   double score=0;int position=-1;
   for(String alias:aliases.getOrDefault(row.get("code").toString(),List.of()))if(query.contains(alias)){score+=5;int p=lower.indexOf(alias);if(p>=0&&position<0)position=p;}
   for(String token:query.split("[\\s，。？！,.?!、；;：:（）()]+"))if(token.length()>=2&&(title.contains(token)||lower.contains(token.toLowerCase(Locale.ROOT)))){score+=4;int p=lower.indexOf(token.toLowerCase(Locale.ROOT));if(p>=0&&position<0)position=p;}
   for(String gram:grams)if(lower.contains(gram)||title.toLowerCase(Locale.ROOT).contains(gram)){score+=gram.length();int p=lower.indexOf(gram);if(p>=0&&position<0)position=p;}
   if(score>0)hits.add(new Hit(score,position,row));
  }
  hits.sort((a,b)->Double.compare(b.score(),a.score()));
  var out=new ArrayList<Map<String,Object>>();
  for(var hit:hits){
   if(out.size()>=5)break;
   var row=hit.row();String content=row.get("content").toString();
   int start=hit.position()<0?0:(hit.position()/800)*800;
   out.add(citation(row,content.substring(start,Math.min(content.length(),start+800)),row.get("section_no").toString()));
  }
  return out;
 }
 Map<String,Object> citation(Map<String,Object> row,String text,String section){return Map.of("document",row.get("code"),"title",row.get("title"),"version",row.get("version"),"revisionId",row.get("id").toString(),"section",section,"text",text);}
}
