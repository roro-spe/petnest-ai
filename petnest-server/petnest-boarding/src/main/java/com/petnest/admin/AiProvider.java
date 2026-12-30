package com.petnest.admin;
import com.fasterxml.jackson.databind.JsonNode;
public interface AiProvider {
 JsonNode generate(String purpose,Object input);
 String source(String purpose); String model(String purpose);
}
