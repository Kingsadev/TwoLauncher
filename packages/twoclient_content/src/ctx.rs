use std::sync::Arc;

use twoclient_db::DbPool;
use twoclient_events::EventBus;
use twoclient_net::RequestClient;

use crate::bundles::Prefetches;
use crate::packages::provider::PackageProviderRegistry;

/// `db` is taken directly not behind a port
/// these tables are shared relational state with cross-entity joins used from
/// four subsystems
#[derive(Clone)]
pub struct ContentCtx {
    pub db: DbPool,
    pub net: RequestClient,
    pub events: EventBus,
    pub providers: PackageProviderRegistry,
    pub prefetches: Arc<Prefetches>,
}

impl ContentCtx {
    #[must_use]
    pub fn new(
        db: DbPool,
        net: RequestClient,
        events: EventBus,
        providers: PackageProviderRegistry,
        prefetches: Arc<Prefetches>,
    ) -> Self {
        Self {
            db,
            net,
            events,
            providers,
            prefetches,
        }
    }
}
