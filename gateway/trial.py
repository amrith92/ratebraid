"""Fixed, local-only HTTP trace. Each peer retains its original schedule across slow replies."""
import concurrent.futures
import csv
import http.client
import random
import sys
import time


def client(port, start, group, index, count, rate, seconds, block):
    source = f'127.{group}.0.{index + 1}'
    conn = http.client.HTTPConnection('127.0.0.1', port, timeout=3, source_address=(source, 0))
    rng = random.Random(20261221 + block * 10000 + group * 100 + index)
    rows = []
    try:
        for i in range(seconds * rate):
            # One requested arrival in each bin, with independent per-peer jitter.
            due = start + ((i * count + index) * 1_000_000_000 // (rate * count))
            due += rng.randrange(1_000_000_000 // (rate * count))
            remaining = due - time.monotonic_ns()
            if remaining > 0:
                time.sleep(remaining / 1e9)
            sent = time.monotonic_ns()
            conn.request('POST', '/checkout', body=b'')
            reply = conn.getresponse()
            reply.read()
            end = time.monotonic_ns()
            if reply.status not in (204, 429) or (reply.status == 429 and reply.getheader('Retry-After') != '1'):
                raise ValueError((source, reply.status))
            rows.append((group, index, i, reply.status, due - start, sent - due, end - due))
    finally:
        conn.close()
    return rows


if __name__ == '__main__':
    port, path, seconds, block = sys.argv[1:]
    with concurrent.futures.ThreadPoolExecutor(max_workers=24) as pool:
        epoch = time.monotonic_ns() + 200_000_000
        futures = [pool.submit(client, int(port), epoch, group, i, count, rate, int(seconds), int(block))
                   for group, count, rate in [(1, 8, 5), (2, 16, 25)] for i in range(count)]
        with open(path, 'w', newline='') as stream:
            writer = csv.writer(stream)
            writer.writerow(['group', 'peer', 'sequence', 'status', 'dueNs', 'lateNs', 'elapsedNs'])
            for future in futures:
                writer.writerows(future.result())
