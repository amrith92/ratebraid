"""Extract a shortest prefix plus each TLC edge and its expected observable state."""
import collections
import re
import sys

states, edges = {}, collections.defaultdict(list)
for line in open(sys.argv[1]):
    edge = re.match(r'(-?\d+) -> (-?\d+) \[label="(\w+)"', line)
    if edge:
        src, dst, action = edge.groups()
        edges[src].append((action, dst))
    elif re.match(r'-?\d+ \[label=', line):
        node = line.split()[0]
        def seq(name):
            return re.search(name + r' = <<([0-9, ]*)>>', line)[1].replace(', ', '') or '-'
        states[node] = re.search(r' t = (\d+)', line)[1], seq('q'), seq('status')
        if 'style = filled' in line:
            first = node
queue = collections.deque([first])
paths = {first: ''}
assert states[first] == ('0', '-', '-')
n = 0
while queue:
    src = queue.popleft()
    for action, dst in edges[src]:
        path = paths[src] + dict(Drain='D', Tick='T', Offer='O', Purge='P', Done='X')[action]
        print(path, *states[dst])
        n += 1
        if dst not in paths:
            paths[dst] = path
            queue.append(dst)
assert paths.keys() == states.keys() == edges.keys()
log = open(sys.argv[2]).read()
assert f'{n+1} states generated, {len(paths)} distinct states found, 0 states left on queue' in log
