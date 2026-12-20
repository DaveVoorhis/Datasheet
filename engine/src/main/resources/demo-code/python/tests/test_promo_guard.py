import unittest
from hooks.promo_guard import PromoDiscountGuard


class TestPromoDiscountGuard(unittest.TestCase):
    def test_approves_default(self):
        guard = PromoDiscountGuard()
        self.assertEqual("APPROVED", guard.handle_trigger({})["status"])


if __name__ == "__main__":
    unittest.main()
