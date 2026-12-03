// Singly linked list of structs allocated from a static pool: push, reverse, remove, sum.
// main returns 1000 * length + sum after the operations (= 9050).

struct Node {
    int value;
    struct Node* next;
};

struct Node pool[16];
int used;

struct Node* alloc_node(int v) {
    if (used >= 16) return null;
    struct Node* n = &pool[used++];
    n->value = v;
    n->next = null;
    return n;
}

void push(struct Node** head, int v) {
    struct Node* n = alloc_node(v);
    n->next = *head;
    *head = n;
}

struct Node* reverse(struct Node* head) {
    struct Node* prev = null;
    while (head != null) {
        struct Node* next = head->next;
        head->next = prev;
        prev = head;
        head = next;
    }
    return prev;
}

// Removes the first node holding v; returns true if one was found.
bool remove_value(struct Node** head, int v) {
    for (struct Node** p = head; *p != null; p = &(*p)->next) {
        if ((*p)->value == v) {
            *p = (*p)->next;
            return true;
        }
    }
    return false;
}

int main() {
    struct Node* list = null;
    for (int i = 1; i <= 10; i++) push(&list, i);
    list = reverse(list);
    if (list->value != 1) return -1;
    if (!remove_value(&list, 5) || remove_value(&list, 42)) return -2;
    int len = 0, sum = 0;
    for (struct Node* n = list; n; n = n->next) {
        len++;
        sum += n->value;
    }
    return 1000 * len + sum;
}
