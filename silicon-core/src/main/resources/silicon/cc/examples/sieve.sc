// Sieve of Eratosthenes. main returns the number of primes below 2000 (= 303).

const int LIMIT = 2000;

bool composite[LIMIT];

int main() {
    int count = 0;
    for (int i = 2; i < LIMIT; i++) {
        if (composite[i]) continue;
        count++;
        for (int j = i * i; j < LIMIT; j += i) composite[j] = true;
    }
    return count;
}
