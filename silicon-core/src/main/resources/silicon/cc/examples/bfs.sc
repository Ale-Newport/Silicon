// Breadth-first search on a small undirected graph stored as adjacency lists.
// main returns the sum of shortest-path distances from vertex 0 (= 18).

const int V = 8;

struct Edge { int from; int to; };

struct Edge edges[] = {{0, 1}, {0, 2}, {1, 3}, {2, 3}, {3, 4}, {4, 5}, {5, 6}, {2, 7}};

int adj[V][V];
int degree[V];

void add_edge(int a, int b) {
    adj[a][degree[a]++] = b;
    adj[b][degree[b]++] = a;
}

void bfs(int start, int* dist) {
    int queue[V];
    int head = 0, tail = 0;
    for (int i = 0; i < V; i++) dist[i] = -1;
    dist[start] = 0;
    queue[tail++] = start;
    while (head < tail) {
        int u = queue[head++];
        for (int k = 0; k < degree[u]; k++) {
            int w = adj[u][k];
            if (dist[w] < 0) {
                dist[w] = dist[u] + 1;
                queue[tail++] = w;
            }
        }
    }
}

int main() {
    int n = sizeof(edges) / sizeof(struct Edge);
    for (int i = 0; i < n; i++) add_edge(edges[i].from, edges[i].to);
    int dist[V];
    bfs(0, dist);
    int total = 0;
    for (int i = 0; i < V; i++) {
        if (dist[i] < 0) return -1;
        total += dist[i];
    }
    return total;
}
