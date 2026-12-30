package ru.sfedu.procurement.search.ranking;

import java.util.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import ru.sfedu.procurement.search.models.ModelRegistry.Bundle;
import static org.junit.jupiter.api.Assertions.*;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;

class BoostRankingTest {
    private final Bundle bundle=new Bundle(UUID.randomUUID(),"M5","gis","a","b","c");
    private static class Local extends BoostRanking {
        int calls;
        boolean fail;
        @Override protected JsonNode send(byte[] payload,long remaining) throws java.io.IOException {
            calls++;
            assertTrue(payload.length<=2*1024*1024);
            var msg=(ObjectNode)JSON.readTree(payload);
            var rows=msg.remove("rows");
            var out=msg.putArray("rows");
            for(int i=rows.size()-1;i>=0;i--) {
                int n=rows.get(i).path("rowId").asInt();
                out.addObject().put("rowId",n).put("raw",n==4096?1:0);
            }
            if(fail && calls==2) out.remove(0);
            return msg;
        }
    }

    @Test void internalTransport() throws Exception {
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),1);
        server.createContext("/v1/score",exchange->{
            var payload=exchange.getRequestBody().readAllBytes();
            if (payload.length==0) exchange.sendResponseHeaders(503,-1);
            else {
                exchange.sendResponseHeaders(200,payload.length);
                exchange.getResponseBody().write(payload);
            }
            exchange.close();
        });
        server.start();
        try {
            var local=new BoostRanking(java.net.URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/v1/score"));
            assertTrue(local.send("{}".getBytes(),2_000_000_000L).isObject());
            assertThrows(java.io.IOException.class,()->local.send(new byte[0],2_000_000_000L));
            assertThrows(java.io.IOException.class,()->local.send(new byte[2100000],2_000_000_000L));
            var row=new BoostRanking.Row(1,"a",List.of(1));
            var interrupted=new BoostRanking() {
                @Override protected JsonNode send(byte[] payload,long budget) throws InterruptedException {
                    throw new InterruptedException();
                }
            };
            assertThrows(IllegalStateException.class,()->interrupted.rank(bundle,List.of(row),Long.MAX_VALUE));
            assertTrue(Thread.interrupted());
        } finally { server.stop(0); }
    }

    @Test void allBatchesOrNone() {
        var rows=new ArrayList<BoostRanking.Row>();
        for(int i=0;i<4097;i++) rows.add(new BoostRanking.Row(i,"key"+i,List.of(0,"71")));
        var local=new Local();
        var result=local.rank(bundle,rows,Long.MAX_VALUE);
        assertEquals(2,local.calls);
        assertEquals(4096,result.getFirst().id());
        assertEquals(0,result.get(1).id());
        local.calls=0;
        local.fail=true;
        assertThrows(IllegalStateException.class,()->local.rank(bundle,rows,Long.MAX_VALUE));
        assertThrows(IllegalStateException.class,()->local.rank(bundle,rows,0));
        var big=new BoostRanking.Row(1,"a",List.of("x".repeat(1100000)));
        assertEquals(2,local.rank(bundle,List.of(big,big),Long.MAX_VALUE).size());
        var huge=new BoostRanking.Row(1,"a",List.of("x".repeat(2200000)));
        assertThrows(IllegalStateException.class,()->local.rank(bundle,List.of(huge),Long.MAX_VALUE));
    }

    @Test void requireOneFinitePrediction() throws Exception {
        for(var bad:List.of("[]","{}","{\"rows\":{}}","{\"rows\":[]}","{\"method\":1,\"rows\":[]}")) {
            var data=JSON.readTree(bad);
            assertThrows(IllegalStateException.class,()->BoostRanking.check(JSON.createObjectNode(),data,0,1,new double[1]));
        }
        for(var bad:List.of("{}", "{\"rowId\":-1}", "{\"rowId\":3}", "{\"rowId\":0}",
                "{\"rowId\":1}", "{\"rowId\":1,\"raw\":1,\"extra\":2}","{\"rowId\":1,\"raw\":1e9999}")) {
            var data=JSON.readTree("{\"rows\":[{\"rowId\":0,\"raw\":1},"+bad+"]}");
            assertThrows(IllegalStateException.class,()->BoostRanking.check(JSON.createObjectNode(),data,0,2,new double[2]));
        }
    }
}
