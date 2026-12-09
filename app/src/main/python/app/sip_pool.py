"""Hunt groups over configured local accounts and static SIP peers."""
import re

NAME = re.compile(r'[A-Za-z0-9_.+*\-]{1,64}\Z')
STRATEGIES = ('priority', 'round_robin', 'least_busy')


def validate_pool(value, account):
    name = str(value.get('name', '')).strip()
    members = value.get('members', [])
    strategy = value.get('strategy', 'priority')
    if not NAME.fullmatch(name) or account(name):
        raise ValueError('线路池号码无效或与分机重复')
    if not isinstance(members, list) or not 1 <= len(members) <= 32 or any(not isinstance(m,str) for m in members) or len(set(members)) != len(members):
        raise ValueError('线路池须包含 1–32 个不重复分机')
    if any(not isinstance(m, str) or not NAME.fullmatch(m) or not account(m) for m in members):
        raise ValueError('线路池成员必须为已配置的分机或中继')
    if strategy not in STRATEGIES:
        raise ValueError('无效调度策略')
    limit = int(value.get('limit', 1))
    if not 1 <= limit <= 100:
        raise ValueError('并发上限须为 1–100')
    return dict(name=name, members=list(members), strategy=strategy, limit=limit,
                enabled=bool(value.get('enabled', True)), failover=bool(value.get('failover', True)))


class Pools:
    def __init__(self, account):
        self.account = account
        self.groups = {}
        self.cursor = {}

    def replace(self, values):
        groups = {}
        for value in values:
            if len(groups)>=128:raise ValueError('最多配置128个线路池')
            g = validate_pool(value, self.account)
            if g['name'] in groups:
                raise ValueError('线路池号码重复')
            groups[g['name']] = g
        self.groups = groups
        self.cursor = {k: v for k, v in self.cursor.items() if k in groups}

    def order(self, name, eligible, active):
        g = self.groups[name]
        members = g['members']
        if not g['enabled']:
            return []
        if g['strategy'] == 'round_robin':
            i = self.cursor.get(name, 0) % len(members)
            members = members[i:] + members[:i]
        result = [m for m in members if eligible(m)]
        if g['strategy'] == 'least_busy':
            result.sort(key=lambda m: active(m))
        return result

    def selected(self, name, member):
        g = self.groups.get(name)
        if g and member in g['members'] and g['strategy'] == 'round_robin':
            self.cursor[name] = (g['members'].index(member) + 1) % len(g['members'])
