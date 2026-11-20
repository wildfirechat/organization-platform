package cn.wildfirechat.org.tree;

import cn.wildfirechat.org.jpa.OrganizationEntity;
import cn.wildfirechat.org.jpa.OrganizationEntityRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * 组织树内存快照。
 *
 * <p>多公司权限过滤需要频繁计算“某节点的全部下级 / 全部祖先 / 所属公司”。当前组织表只有
 * parentId，递归 SQL 在不同数据库（MySQL/H2/达梦）方言不一致，而组织节点量级通常在千级，
 * 因此用一次性全量快照在内存里算，组织写操作后失效重建。
 */
@Component
public class OrganizationTreeCache {

    @Autowired
    private OrganizationEntityRepository organizationEntityRepository;

    private volatile Snapshot snapshot;

    public void invalidate() {
        snapshot = null;
    }

    public Snapshot get() {
        Snapshot s = snapshot;
        if (s == null) {
            synchronized (this) {
                s = snapshot;
                if (s == null) {
                    s = build();
                    snapshot = s;
                }
            }
        }
        return s;
    }

    private Snapshot build() {
        List<OrganizationEntity> all = organizationEntityRepository.findAll();
        return new Snapshot(all);
    }

    public OrganizationEntity node(int id) {
        return get().nodes.get(id);
    }

    public boolean exists(int id) {
        return get().nodes.containsKey(id);
    }

    public boolean isCompany(int id) {
        OrganizationEntity entity = node(id);
        return entity != null && entity.parentId == 0;
    }

    public int companyOf(int orgId) {
        OrganizationEntity entity = node(orgId);
        if (entity == null) {
            return 0;
        }
        int current = orgId;
        int guard = 0;
        while (entity.parentId > 0) {
            current = entity.parentId;
            entity = node(current);
            if (entity == null || ++guard > 1000) {
                return 0;
            }
        }
        return current;
    }

    /** 祖先路径（不含自身），从根到父节点 */
    public List<Integer> ancestors(int orgId) {
        LinkedList<Integer> result = new LinkedList<>();
        OrganizationEntity entity = node(orgId);
        int guard = 0;
        while (entity != null && entity.parentId > 0) {
            result.addFirst(entity.parentId);
            entity = node(entity.parentId);
            if (++guard > 1000) {
                break;
            }
        }
        return result;
    }

    /** 自身 + 全部下级 */
    public Set<Integer> subtree(int orgId) {
        return get().subtree(orgId);
    }

    /** 下级（不含自身） */
    public Set<Integer> descendants(int orgId) {
        Set<Integer> result = subtree(orgId);
        result.remove(orgId);
        return result;
    }

    public List<Integer> roots() {
        return get().roots;
    }

    public List<OrganizationEntity> children(int orgId) {
        List<Integer> ids = get().children.get(orgId);
        List<OrganizationEntity> result = new ArrayList<>();
        if (ids != null) {
            for (Integer id : ids) {
                OrganizationEntity entity = node(id);
                if (entity != null) {
                    result.add(entity);
                }
            }
        }
        return result;
    }

    public Collection<OrganizationEntity> all() {
        return get().nodes.values();
    }

    public static final class Snapshot {
        private final Map<Integer, OrganizationEntity> nodes = new HashMap<>();
        private final Map<Integer, List<Integer>> children = new HashMap<>();
        private final List<Integer> roots = new ArrayList<>();
        private final Map<Integer, Set<Integer>> subtreeCache = new HashMap<>();

        Snapshot(List<OrganizationEntity> organizations) {
            for (OrganizationEntity entity : organizations) {
                nodes.put(entity.id, entity);
            }
            for (OrganizationEntity entity : organizations) {
                if (entity.parentId > 0) {
                    children.computeIfAbsent(entity.parentId, k -> new ArrayList<>()).add(entity.id);
                } else {
                    roots.add(entity.id);
                }
            }
            Comparator<Integer> comparator = (left, right) -> {
                OrganizationEntity a = nodes.get(left);
                OrganizationEntity b = nodes.get(right);
                if (a == null || b == null) {
                    return 0;
                }
                if (a.sort != b.sort) {
                    return Integer.compare(a.sort, b.sort);
                }
                return Integer.compare(a.id, b.id);
            };
            children.values().forEach(list -> list.sort(comparator));
            roots.sort(comparator);
        }

        Set<Integer> subtree(int orgId) {
            synchronized (subtreeCache) {
                return new HashSet<>(computeSubtree(orgId));
            }
        }

        private Set<Integer> computeSubtree(int orgId) {
            Set<Integer> cached = subtreeCache.get(orgId);
            if (cached != null) {
                return cached;
            }
            Set<Integer> result = new LinkedHashSet<>();
            ArrayDeque<Integer> queue = new ArrayDeque<>();
            queue.add(orgId);
            while (!queue.isEmpty()) {
                Integer current = queue.poll();
                if (!result.add(current)) {
                    continue;
                }
                List<Integer> childIds = children.get(current);
                if (childIds != null) {
                    queue.addAll(childIds);
                }
            }
            subtreeCache.put(orgId, result);
            return result;
        }
    }
}
