package io.github.xiaowuiot.env.platform.data;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.common.DataScope;
import io.github.xiaowuiot.env.platform.ledger.LedgerSupport;
import io.github.xiaowuiot.env.platform.ledger.Site;

import java.util.List;

/**
 * 监测数据查询的数据范围：按站点查时站点要在范围内，按数采仪查时数采仪所在站点要在范围内（没挂站点的只有不受限的用户能看）。
 */
public class DataScopes {

    private final LedgerSupport support;
    private final DauCatalog daus;

    public DataScopes(LedgerSupport support, DauCatalog daus) {
        this.support = support;
        this.daus = daus;
    }

    public DataScope current() {
        return support.scope();
    }

    /** 站点存在且在范围内。 */
    public Site site(long siteId) {
        return support.site(siteId);
    }

    /** 数采仪存在且在范围内。 */
    public DauCatalog.DauInfo dau(long dauId) {
        DauCatalog.DauInfo d = daus.load(dauId)
                .orElseThrow(() -> BizException.notFound(Messages.get("platform.entity.dau")));
        if (!current().allows(d.orgId())) {
            throw new BizException(CommonError.FORBIDDEN, Messages.get("platform.scope.noDevice"));
        }
        return d;
    }

    /** 按站点或数采仪（二选一，都给时以数采仪为准）取要查的数采仪。 */
    public List<DauCatalog.DauInfo> target(Long siteId, Long dauId) {
        if (dauId != null) {
            return List.of(dau(dauId));
        }
        if (siteId != null) {
            site(siteId);
            return daus.bySites(List.of(siteId));
        }
        throw BizException.i18n(CommonError.BAD_REQUEST, "platform.data.targetRequired");
    }
}
