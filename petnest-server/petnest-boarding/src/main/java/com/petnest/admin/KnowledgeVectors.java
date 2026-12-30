package com.petnest.admin;
import java.util.*;
import org.springframework.ai.document.Document;
public interface KnowledgeVectors {void add(List<Document> documents);List<Document> search(String query,List<String> revisions);}
