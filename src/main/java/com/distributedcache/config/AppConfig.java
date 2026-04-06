package com.distributedcache.config;

import com.distributedcache.cluster.ClusterManager;
import com.distributedcache.cluster.ConsistentHashRing;
import com.distributedcache.cluster.Node;
import com.distributedcache.core.LRUCache;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.List;

@Configuration
public class AppConfig {

    @Bean
    public LRUCache lruCache(CacheProperties props) {
        return new LRUCache(props.getMaxSize());
    }

    @Bean
    public ConsistentHashRing consistentHashRing(ClusterProperties props) {
        ConsistentHashRing ring = new ConsistentHashRing(props.getVirtualNodes());
        List<Node> nodes = parseNodes(props.getNodes());
        nodes.forEach(ring::addNode);
        return ring;
    }

    @Bean
    public Node selfNode(ClusterProperties props) {
        return new Node(props.getNodeId(), props.getHost(), props.getPort());
    }

    @Bean
    public List<Node> clusterNodes(ClusterProperties props) {
        return parseNodes(props.getNodes());
    }

    @Bean
    public RestTemplate restTemplate() {
        var factory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2000);
        factory.setReadTimeout(5000);
        return new org.springframework.web.client.RestTemplate(factory);
    }

    private List<Node> parseNodes(String nodesConfig) {
        List<Node> nodes = new ArrayList<>();
        for (String entry : nodesConfig.split(",")) {
            String[] parts = entry.trim().split(":");
            if (parts.length == 3) {
                nodes.add(new Node(parts[0].trim(), parts[1].trim(), Integer.parseInt(parts[2].trim())));
            }
        }
        return nodes;
    }
}
