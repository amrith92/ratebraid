    long detachIdle(long now, long rate, long cap, long amount) {
        if(shards.length != 1 || rates.length != 1 || cap < ONE || rate < 0 ||
            amount <= 0 || caps[0]-cap != amount || now < shards[0].last[0])
            throw new IllegalArgumentException("single budget shrink");
        Shard s=shards[0];
        refill(s,0,now);
        if(s.credit[0] < amount)throw new IllegalStateException("insufficient idle credit");
        s.credit[0]-=amount;
        if(resize(now,rate,cap,0)!=0)throw new AssertionError("clip after debit");
        return amount;
    }

    long resize(long now, long rate, long cap, long incoming) {
        if (shards.length!=1 || rates.length!=1 || cap<ONE || rate<0 || incoming<0
                || now<shards[0].last[0]) throw new IllegalArgumentException();
        Shard s=shards[0];
        refill(s,0,now);
        long total=Math.addExact(s.credit[0],incoming);
        s.credit[0]=Math.min(cap,total);
        s.remainder[0]=0;
        rates[0]=rate;
        setRate(s,0,rate);
        s.cap[0]=caps[0]=cap;
        return total-s.credit[0];
    }
}
