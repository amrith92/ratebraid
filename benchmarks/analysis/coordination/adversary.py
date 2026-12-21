"""Exercise every depth-three path, including both final interval endpoints."""
from itertools import product

assert __debug__
for choices in product((0, 31), repeat=3):
    left, den = 1, 4
    phases = []
    for side in choices:
        left, den = 32*left+side, 32*den
        assert den <= 4*left and 2*(left+1) <= den
        phases.append((left, den))
    for a in (left, left+1):
        rates = a, den-a
        balances = [0, 0]
        for k, n in phases:
            assert k*den <= a*n <= (k+1)*den
            for w in (0, 1):
                balances[w] = min(4*den, balances[w]+16*rates[w])
                assert balances[w] == 4*den
            for j in range(1, n+1):
                if j > 1:
                    for w in (0, 1):
                        balances[w] = min(4*den, balances[w]+rates[w])
                worker = int((j-1)*k//n == j*k//n)
                balances[worker] -= den
                assert balances[worker] >= 0
                remainder = (j*k % n)*(den//n)
                assert 4*den-balances[0]+remainder <= 2*den
                assert 4*den-balances[1] <= den+remainder+j*(den//n)
print('All eight paths and both final endpoints feasible without transfers')
