// bench_graph: breadth-first shortest paths on a 48x48 grid graph, once without and once with
// walls. Self-checks: on the open grid every distance is the Manhattan distance; on the walled
// grid the distances are a valid BFS certificate (the source is 0, neighbours differ by at most 1,
// every other reached cell has a neighbour one step closer, walls are never reached).

const int G = 48;
int dist[2304];
int queue[2304];
bool wall[2304];

int bfs(int src) {
    for (int i = 0; i < G * G; i++) dist[i] = -1;
    int head = 0, tail = 0, reached = 0;
    dist[src] = 0;
    queue[tail++] = src;
    while (head < tail) {
        int v = queue[head++];
        reached++;
        int x = v % G, y = v / G;
        int nb[4];
        int k = 0;
        if (x > 0) nb[k++] = v - 1;
        if (x < G - 1) nb[k++] = v + 1;
        if (y > 0) nb[k++] = v - G;
        if (y < G - 1) nb[k++] = v + G;
        for (int i = 0; i < k; i++) {
            int u = nb[i];
            if (!wall[u] && dist[u] < 0) {
                dist[u] = dist[v] + 1;
                queue[tail++] = u;
            }
        }
    }
    return reached;
}

bool certificate(int src) {
    if (dist[src] != 0) return false;
    for (int v = 0; v < G * G; v++) {
        if (dist[v] < 0) continue;
        if (wall[v]) return false;
        int x = v % G, y = v / G;
        bool closer = v == src;
        for (int d = 0; d < 4; d++) {
            int nx = x + (d == 0 ? -1 : d == 1 ? 1 : 0), ny = y + (d == 2 ? -1 : d == 3 ? 1 : 0);
            if (nx < 0 || ny < 0 || nx >= G || ny >= G) continue;
            int u = ny * G + nx;
            if (wall[u]) continue;
            if (dist[u] < 0) return false;          // a reached cell's open neighbour must be reached
            int diff = dist[u] - dist[v];
            if (diff > 1 || diff < -1) return false;
            if (dist[u] == dist[v] - 1) closer = true;
        }
        if (!closer) return false;
    }
    return true;
}

int main() {
    uint start = cycles();
    bool ok = bfs(0) == G * G;
    for (int v = 0; v < G * G; v++) if (dist[v] != v % G + v / G) ok = false;
    for (int y = 4; y < G; y += 6)          // horizontal walls with gaps
        for (int x = 0; x < G; x++) wall[y * G + x] = (x + y) % 11 != 0;
    for (int i = 0; i < 150; i++) wall[rand_next() % (uint)(G * G)] = true;
    wall[0] = false;
    int reached = bfs(0);
    if (!certificate(0)) ok = false;
    int far = 0;
    for (int v = 0; v < G * G; v++) if (dist[v] > far) far = dist[v];
    uint elapsed = cycles() - start;
    printf("bench graph:    %s %8u cycles (%d cells reached, farthest %d)\n", ok ? "ok    " : "FAILED", elapsed, reached, far);
    return ok ? 0 : 1;
}
