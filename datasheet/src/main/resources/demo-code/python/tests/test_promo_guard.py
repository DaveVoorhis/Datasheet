import unittest
from hooks.promo_guard import PromoDiscountGuard


class TestPromoDiscountGuard(unittest.TestCase):
    def setUp(self):
        self.guard = PromoDiscountGuard()

    def test_approves_default(self):
        self.assertEqual("APPROVED", self.guard.handle_trigger({})["status"])

    def test_approves_valid_discount(self):
        res = self.guard.handle_trigger({"columnName": "discount", "newValue": 0.25})
        self.assertEqual("APPROVED", res["status"])

    def test_rejects_excessive_discount(self):
        res = self.guard.handle_trigger({"columnName": "discount", "newValue": 0.55})
        self.assertEqual("REJECTED", res["status"])

    def test_rejects_negative_stock(self):
        res = self.guard.handle_trigger({"columnName": "stock", "newValue": -3})
        self.assertEqual("REJECTED", res["status"])


if __name__ == "__main__":
    unittest.main()
